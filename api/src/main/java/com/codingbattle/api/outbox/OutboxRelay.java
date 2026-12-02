package com.codingbattle.api.outbox;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpAuthenticationException;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.AmqpIOException;
import org.springframework.amqp.AmqpTimeoutException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 아웃박스 릴레이. 아직 보내지 않은 아웃박스 행을 0.5초마다 읽어 RabbitMQ로 보낸다.
 *
 * <p>한 차례에 하는 일:
 * <ol>
 *   <li>안 보낸 행을 오래된 것부터 batch-size개 읽는다.</li>
 *   <li>모두 보낸다. 메시지마다 CorrelationData를 붙여서, RabbitMQ가 메시지마다 받았는지 따로 알려 주게 한다
 *       (correlated publisher confirm).</li>
 *   <li>확인을 기다린다(모두 합쳐 confirm-timeout까지). 받았다(ack)는 확인이 왔고 돌려받지도(return) 않은 메시지만 보낸
 *       것으로 친다.</li>
 *   <li>보낸 행에만 sent_at을 적는다. 나머지는 다음 차례에 다시 보낸다.</li>
 * </ol>
 *
 * <p>sent_at은 확인을 받은 "뒤에" 적는다. 먼저 적으면 그다음에 보내다 실패하거나 서버가 죽었을 때 나가지 않은 요청이
 * 보낸 것으로 남고, 그 제출은 채점되지 않는다(유실). api를 다시 켜야 끝나지 않은 제출로 보고 다시 보낸다
 * (UnfinishedSubmissionResender). 뒤에 적으면 반대로, 확인을 받고 sent_at을 적기 전에 서버가 죽었을 때 같은 요청이 한 번
 * 더 나간다(중복). 유실은 누가 api를 다시 켜기 전까지 풀리지 않지만 중복은 받는 쪽에서 바로 걸러 낼 수 있으므로 중복 쪽을
 * 고른다. 이것이 "적어도 한 번(at-least-once)" 전달이다. 워커는 같은 제출을 한 번 더 채점할 뿐이고, api는 채점 결과를
 * 조건부 UPDATE로 받으므로 두 번째 결과는 아무것도 바꾸지 못한다(SubmissionStatusUpdater).
 *
 * <p>행을 잠그지 않는 이유: api는 한 대뿐이고, 스케줄러는 이 메서드를 앞 차례가 끝난 뒤에야 다시 부른다(fixed delay).
 * 스케줄러 스레드가 둘이어도(3단계부터, config.SchedulingConfig) 같은 작업을 겹쳐 돌리지는 않는다. 같은 행을 두 곳에서
 * 동시에 보낼 일이 없다. api를 두 대 띄우면 두 릴레이가 같은 행을 함께 읽어 같은 요청을 두 번씩 보낸다(결과는 틀리지 않지만
 * 채점을 두 번 한다). 그때는 {@code SELECT ... FOR UPDATE SKIP LOCKED}로 읽어 다른 릴레이가 잡고 있는 행은 건너뛰고, 읽기부터
 * sent_at 쓰기까지를 한 트랜잭션으로 묶어 그동안 행을 잠가 두어야 한다.
 *
 * <p>한 번에 한 차례씩만 불린다고 보고 짠 클래스다(필드를 잠그지 않는다). 여러 스레드에서 동시에 부르면 안 된다. 차례마다
 * 도는 스레드가 바뀔 수는 있지만, 스케줄러가 앞 차례를 마친 뒤에 다음 차례를 맡기므로 앞 차례가 바꾼 필드가 그대로 보인다.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    /** 이름이 빈 문자열인 기본 교환기. 라우팅 키와 이름이 같은 큐에 메시지를 넣는다. */
    private static final String DEFAULT_EXCHANGE = "";

    private final OutboxRepository outboxRepository;
    private final RabbitTemplate rabbitTemplate;
    private final OutboxProperties properties;

    /** RabbitMQ에 연결하지 못했을 때, 이 시각까지는 다시 해 보지 않는다. */
    private Instant pausedUntil = Instant.MIN;

    /** 앞 차례에 보내지 못한 메시지가 있었는지. 실패가 이어지는 동안 같은 경고를 0.5초마다 남기지 않으려고 기억한다. */
    private boolean failing;

    public OutboxRelay(OutboxRepository outboxRepository, RabbitTemplate rabbitTemplate, OutboxProperties properties) {
        // publisher confirm이 꺼져 있으면 확인이 오지 않아 sent_at을 영영 적지 못하고, 같은 요청을 끝없이 다시 보낸다.
        if (!rabbitTemplate.getConnectionFactory().isPublisherConfirms()) {
            throw new IllegalStateException(
                    "The outbox relay needs publisher confirms. Set spring.rabbitmq.publisher-confirm-type=correlated.");
        }
        this.outboxRepository = outboxRepository;
        this.rabbitTemplate = rabbitTemplate;
        this.properties = properties;
    }

    /**
     * 한 차례 보낸다. 앞 차례가 끝나고 relay-interval(기본 0.5초)이 지나면 다시 불린다.
     *
     * <p>트랜잭션으로 감싸지 않는다. SELECT와 UPDATE가 각각 커넥션을 잠깐 빌렸다 돌려주므로, 확인을 기다리는 동안(최대
     * confirm-timeout) DB 커넥션을 쥐고 있지 않는다.
     */
    @Scheduled(fixedDelayString = "${app.outbox.relay-interval:500ms}")
    public void relay() {
        if (Instant.now().isBefore(pausedUntil)) {
            return;
        }
        List<OutboxEvent> events = outboxRepository.findUnsent(properties.batchSize());
        if (events.isEmpty()) {
            return;
        }
        Round round = publishAndAwaitConfirms(events);
        outboxRepository.markSent(round.confirmedIds(), Instant.now());
        report(round, events.size());
    }

    private Round publishAndAwaitConfirms(List<OutboxEvent> events) {
        List<String> failures = new ArrayList<>();

        // 1. 모두 보낸다. 하나 보내고 확인을 기다렸다가 다음 것을 보내면 메시지 수만큼 왕복 시간이 쌓인다.
        List<Published> published = new ArrayList<>();
        for (OutboxEvent event : events) {
            CorrelationData correlation = new CorrelationData();
            try {
                rabbitTemplate.send(DEFAULT_EXCHANGE, event.type().queue(), toMessage(event), correlation);
                published.add(new Published(event, correlation));
            } catch (AmqpConnectException | AmqpAuthenticationException | AmqpTimeoutException | AmqpIOException e) {
                // RabbitMQ에 닿지 못했다. 연결을 거절당했거나 연결이 닫혔다(AmqpConnectException). 로그인을 거절당했다
                // (AmqpAuthenticationException). 연결을 맺는 핸드셰이크가 제한 시간 안에 끝나지 않았다(AmqpTimeoutException).
                // 주고받는 중에 연결이 끊겼다(AmqpIOException). 연결이 없으면 send()는 부를 때마다 새로 연결해 보므로, 계속
                // 보내면 남은 행마다 같은 실패를 되풀이한다(핸드셰이크가 멈춘 것이면 행마다 제한 시간만큼 기다린다). 그래서
                // 이번 차례는 여기서 멈춘다. 0.5초마다 다시 해 보면 실패 로그만 쌓이므로(로그인 거절은 RabbitMQ 로그에도
                // 쌓인다), 리스너 컨테이너처럼 connect-retry-delay만큼 쉬었다가 다시 해 본다.
                failures.add(describe(event, e.toString()));
                pausedUntil = Instant.now().plus(properties.connectRetryDelay());
                break;
            } catch (AmqpException e) {
                // 연결 문제는 위에서 걸렀다. 이 메시지만의 문제일 수 있으므로 이 행은 다음 차례에 다시 보내고, 뒤의 행이
                // 막히지 않게 나머지는 계속 보낸다.
                failures.add(describe(event, e.toString()));
            }
        }

        // 2. 보낸 메시지마다 확인을 기다린다.
        long deadline = System.nanoTime() + properties.confirmTimeout().toNanos();
        List<Long> confirmedIds = new ArrayList<>();
        for (Published p : published) {
            String failure = awaitConfirm(p.correlation(), deadline);
            if (failure == null) {
                confirmedIds.add(p.event().id());
            } else {
                failures.add(describe(p.event(), failure));
            }
        }
        return new Round(confirmedIds, failures);
    }

    /**
     * 저장한 JSON을 바꾸지 않고 그대로 본문에 담는다. 받는 쪽(워커)은 본문을 매개변수 타입으로 읽으므로 타입을 알려 주는
     * 헤더(__TypeId__)는 붙이지 않는다.
     */
    private static Message toMessage(OutboxEvent event) {
        MessageProperties messageProperties = new MessageProperties();
        messageProperties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        messageProperties.setContentEncoding(StandardCharsets.UTF_8.name());
        // RabbitMQ가 다시 시작돼도 메시지가 남도록 디스크에 쓰게 한다. quorum queue는 이 값과 상관없이 늘 디스크에 쓰지만,
        // 큐 종류가 바뀌어도 메시지를 잃지 않게 분명히 적어 둔다.
        messageProperties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        // 어느 행에서 나온 메시지인지. 같은 행을 다시 보내면 messageId도 같아서 관리 화면에서 중복을 알아볼 수 있다.
        messageProperties.setMessageId("outbox-" + event.id());
        return new Message(event.payload().getBytes(StandardCharsets.UTF_8), messageProperties);
    }

    /** 확인을 기다린다. 보낸 것으로 칠 수 있으면 null, 아니면 그 이유를 돌려준다. */
    private String awaitConfirm(CorrelationData correlation, long deadlineNanos) {
        try {
            CorrelationData.Confirm confirm = correlation.getFuture()
                    .get(Math.max(0, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (!confirm.ack()) {
                // RabbitMQ가 받지 못했다고 알렸다(nack). 큐가 받기를 거절했거나 메시지를 보낸 채널이 닫혔을 때다.
                return "nack (" + confirm.reason() + ")";
            }
            // ack는 "RabbitMQ가 받았다"는 뜻일 뿐이다. 넣을 큐가 없으면 RabbitMQ는 메시지를 돌려보내고(mandatory) 그다음에
            // ack를 보낸다. Spring AMQP는 돌려받은 메시지를 CorrelationData에 적은 뒤에 확인을 알리므로 여기서 보면 된다.
            ReturnedMessage returned = correlation.getReturned();
            if (returned != null) {
                return "returned (" + returned.getReplyText() + ")";
            }
            return null;
        } catch (TimeoutException e) {
            return "no confirm within " + properties.confirmTimeout();
        } catch (ExecutionException e) {
            return e.getCause().toString();
        } catch (InterruptedException e) {
            // 서버가 꺼지는 중이다. 확인을 못 받은 행은 다음에 뜰 때 다시 보낸다.
            Thread.currentThread().interrupt();
            return "interrupted";
        }
    }

    /** 실패가 시작될 때 한 번 WARN으로 남기고, 이어지는 동안은 DEBUG로만 남긴다. 다시 보내지면 INFO로 알린다. */
    private void report(Round round, int attempted) {
        int sent = round.confirmedIds().size();
        if (round.failures().isEmpty()) {
            if (failing) {
                log.info("Outbox relay is sending again: sent {} event(s)", sent);
            } else {
                log.debug("Sent {} outbox event(s)", sent);
            }
            failing = false;
            return;
        }
        String message = "Sent {} of {} outbox event(s); the rest stay unsent and are retried. First failure: {}";
        if (failing) {
            log.debug(message, sent, attempted, round.failures().getFirst());
        } else {
            log.warn(message, sent, attempted, round.failures().getFirst());
        }
        failing = true;
    }

    private static String describe(OutboxEvent event, String failure) {
        return "outbox " + event.id() + " (" + event.type() + " " + event.aggregateId() + "): " + failure;
    }

    private record Published(OutboxEvent event, CorrelationData correlation) {
    }

    /**
     * @param confirmedIds RabbitMQ가 받았다고 확인한 행
     * @param failures     보내지 못한 행과 그 이유. 연결이 안 돼 이번 차례를 멈췄다면 시도하지 않은 행은 들어 있지 않다
     */
    private record Round(List<Long> confirmedIds, List<String> failures) {
    }
}
