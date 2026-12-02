package com.codingbattle.api;

import com.codingbattle.common.judge.JudgeQueues;
import com.codingbattle.common.judge.JudgeRequestMessage;
import com.codingbattle.common.judge.JudgeResultMessage;
import com.codingbattle.common.judge.Verdict;
import com.rabbitmq.client.Channel;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongFunction;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/**
 * 통합 테스트에서 judge-worker 대신 judge.request 큐를 받는 가짜 워커. 진짜 워커처럼 요청을 하나씩 받아(prefetch 1)
 * JUDGING을 보내고, 정해 둔 결과로 DONE을 보낸 뒤, 두 소식을 RabbitMQ가 받았다는 확인을 받고 나서야 요청을 ack한다.
 * 결과를 정해 두지 않은 코드는 AC다. Docker로 채점하지 않으므로 채점 이미지가 없어도 된다.
 *
 * <p>모든 통합 테스트가 이 객체 하나를 같이 쓴다. {@link #uniqueCode}로 테스트마다 다른 코드를 써야 서로 섞이지 않는다.
 */
public class FakeWorker {

    /** 이 워커의 리스너 컨테이너를 만드는 빈 이름({@link MessagingTestConfiguration}). */
    public static final String CONTAINER_FACTORY = "fakeWorkerContainerFactory";

    /** 테스트가 실패해서 latch를 풀어 주지 못해도 워커가 영영 묶여 있지 않게 하는 상한. */
    private static final Duration MAX_HOLD = Duration.ofSeconds(30);

    private static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(10);

    /** {@link #alwaysRequeue}로 정한 요청을 이만큼 받으면 더는 돌려보내지 않는다. 배달 한도보다 넉넉히 크다. */
    private static final int MAX_REQUEUED_DELIVERIES = 10;

    private static final Script UNSCRIPTED = new Script();

    private final RabbitTemplate rabbitTemplate;
    private final Map<String, Script> scripts = new ConcurrentHashMap<>();
    private final Map<String, List<Delivery>> deliveries = new ConcurrentHashMap<>();

    public FakeWorker(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    /** 다른 테스트의 코드와 겹치지 않는 제출 코드. label은 로그에서 알아보기 위한 것이다. */
    public static String uniqueCode(String label) {
        return "public class Main { } // " + label + " " + UUID.randomUUID();
    }

    /** code를 채점하면 이 결과로 DONE을 보낸다. */
    public void willFinish(String code, Verdict verdict, String failedCase, Integer timeMs, String message) {
        script(code).done = id -> JudgeResultMessage.done(id, verdict, failedCase, timeMs, message);
    }

    /** code의 요청을 받으면 release가 풀릴 때까지 아무것도 보내지 않는다. 그동안 제출은 PENDING에 머문다. */
    public void holdBeforeJudging(String code, CountDownLatch release) {
        script(code).beforeJudging = release;
    }

    /** code의 요청을 받으면 JUDGING을 보낸 뒤 release가 풀릴 때까지 DONE을 보내지 않는다. 그동안 제출은 JUDGING에 머문다. */
    public void holdBeforeDone(String code, CountDownLatch release) {
        script(code).beforeDone = release;
    }

    /**
     * code의 요청은 JUDGING만 보내고 매번 ack 대신 reject(requeue=true)로 큐에 돌려보낸다. 채점을 끝내지 못하는 워커와 같다.
     * RabbitMQ는 돌아온 횟수를 세다가 배달 한도를 넘으면 요청을 judge.request.dlq로 옮긴다.
     *
     * <p>basic.nack(requeue=true)를 쓰면 안 된다. RabbitMQ 4(이 테스트의 rabbitmq:4-management로 쟀다)는 nack으로 돌아온
     * 메시지를 배달 실패로 세지 않아서(x-acquired-count만 오르고 x-delivery-count는 그대로다) DLQ로 영영 가지 않는다.
     * reject(requeue=true)와, ack하지 않은 채 채널이나 연결이 끊긴 경우(워커를 kill -9 했을 때)는 센다.
     */
    public void alwaysRequeue(String code) {
        script(code).requeueForever = true;
    }

    /** code의 요청을 받은 횟수. 다시 배달된 것도 센다. */
    public int deliveryCount(String code) {
        return deliveries(code).size();
    }

    /** code의 요청을 받을 때마다 남긴 기록. 받은 순서대로다. */
    public List<Delivery> deliveries(String code) {
        return deliveries.getOrDefault(code, List.of());
    }

    @RabbitListener(queues = JudgeQueues.REQUEST, containerFactory = CONTAINER_FACTORY)
    public void onRequest(JudgeRequestMessage request, Message message, Channel channel) throws IOException {
        String code = request.code();
        deliveries.computeIfAbsent(code, unused -> new CopyOnWriteArrayList<>()).add(new Delivery(request, message));
        Script script = scripts.getOrDefault(code, UNSCRIPTED);
        long deliveryTag = message.getMessageProperties().getDeliveryTag();

        hold(script.beforeJudging);
        sendConfirmed(JudgeResultMessage.judging(request.submissionId()));
        if (script.requeueForever) {
            // 배달 한도가 듣지 않게 되더라도 이 요청이 끝없이 돌며 다른 테스트를 방해하지 않도록, 너무 많이 받으면 더는
            // 돌려보내지 않는다(requeue=false로 거절하면 RabbitMQ가 바로 judge.request.dlq로 옮긴다).
            boolean requeue = deliveryCount(code) < MAX_REQUEUED_DELIVERIES;
            channel.basicReject(deliveryTag, requeue);
            return;
        }
        hold(script.beforeDone);
        sendConfirmed(script.done.apply(request.submissionId()));
        channel.basicAck(deliveryTag, false);
    }

    /** 진짜 워커처럼 결과를 RabbitMQ가 받았다는 확인을 기다린다. 확인을 받기 전에 요청을 ack하면 결과를 잃을 수 있다. */
    private void sendConfirmed(JudgeResultMessage result) {
        CorrelationData correlation = new CorrelationData();
        rabbitTemplate.convertAndSend("", JudgeQueues.RESULT, result, correlation);
        try {
            CorrelationData.Confirm confirm = correlation.getFuture().get(CONFIRM_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            if (!confirm.ack() || correlation.getReturned() != null) {
                throw new IllegalStateException("RabbitMQ did not take the result " + result + ": " + confirm);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while sending " + result, e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("No confirm for " + result, e);
        }
    }

    private Script script(String code) {
        return scripts.computeIfAbsent(code, unused -> new Script());
    }

    private static void hold(CountDownLatch release) {
        if (release == null) {
            return;
        }
        try {
            if (!release.await(MAX_HOLD.toSeconds(), TimeUnit.SECONDS)) {
                throw new IllegalStateException("The test did not release the fake worker within " + MAX_HOLD);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while holding a request", e);
        }
    }

    /**
     * 요청을 한 번 받은 기록.
     *
     * @param request 본문을 읽은 값
     * @param message 받은 메시지 그대로(본문 바이트와 헤더, 속성)
     */
    public record Delivery(JudgeRequestMessage request, Message message) {
    }

    /** 코드 하나에 대해 정해 둔 동작. 테스트 스레드가 쓰고 워커 스레드가 읽으므로 volatile이다. */
    private static final class Script {
        volatile CountDownLatch beforeJudging;
        volatile CountDownLatch beforeDone;
        volatile LongFunction<JudgeResultMessage> done = id -> JudgeResultMessage.done(id, Verdict.AC, null, 1, null);
        volatile boolean requeueForever;
    }
}
