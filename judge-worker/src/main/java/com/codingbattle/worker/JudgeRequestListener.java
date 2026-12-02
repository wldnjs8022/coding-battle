package com.codingbattle.worker;

import com.codingbattle.common.judge.JudgeQueues;
import com.codingbattle.common.judge.JudgeRequestMessage;
import com.codingbattle.common.judge.JudgeResultMessage;
import com.codingbattle.common.judge.Verdict;
import com.codingbattle.judge.JudgeResult;
import com.rabbitmq.client.Channel;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * judge.request 큐에서 채점 요청을 하나씩 받아 채점하고, 결과를 judge.result 큐로 보낸다.
 *
 * <ol>
 *   <li>JUDGING을 보낸다. 못 보내도 계속한다.</li>
 *   <li>채점한다({@link SubmissionJudger}).</li>
 *   <li>DONE을 보내고 RabbitMQ의 확인(publisher confirm)을 기다린다.</li>
 *   <li>확인을 받은 뒤에야 요청을 ack한다. ack한 요청은 큐에서 지워진다.</li>
 * </ol>
 *
 * <h2>ack하지 않을 때</h2>
 * 수동 ack라서 요청마다 basicAck, basicReject, basicNack 중 하나를 꼭 부른다. 아무것도 부르지 않으면 요청은 채널이 닫힐
 * 때까지 이 consumer에 묶이고, prefetch가 1이라 이 consumer는 다음 요청을 받지 못한다.
 * <ul>
 *   <li>basicReject(requeue=true): DONE을 확인받지 못했거나 예상하지 못한 예외가 났다. 요청은 큐로 돌아가 다시 배달되고,
 *       RabbitMQ는 이것을 배달 실패로 센다(x-delivery-count). 실패 횟수가 x-delivery-limit(2)을 넘으면, 즉 세 번째 배달에서도
 *       실패하면 요청을 judge.request.dlq로 옮기고, api가 그 제출을 SYSTEM_ERROR로 끝낸다.</li>
 *   <li>basicNack(requeue=true): 워커를 끄는 신호에 채점이 끊겼거나({@link JudgeResult#interrupted()}), 워커를 끄는 중에
 *       SYSTEM_ERROR가 나왔다(아래 "워커가 죽거나 꺼질 때"). 결과를 보내지 않고 요청을 돌려놓는다. 요청의 잘못이 아니므로 실패로
 *       세지 않으려고 reject 대신 nack을 쓴다.</li>
 * </ul>
 * RabbitMQ 4의 quorum queue는 reject(requeue=true)와 ack 없이 끊긴 consumer만 배달 실패로 세고, nack(requeue=true)은 세지
 * 않는다(x-acquired-count만 는다). RabbitMQ 4.4.1에서 재 보니 nack으로 돌려보낸 메시지는 열 번 넘게 다시 배달돼도 DLQ로 가지
 * 않았고, reject하거나 채널을 닫은 메시지는 세 번 배달된 뒤 DLQ로 갔다. 계속 실패하는 요청을 nack으로 돌려보내면 끝없이 다시
 * 채점하게 된다.
 *
 * <h2>워커가 죽거나 꺼질 때</h2>
 * ack하지 않은 요청은 그 채널이 닫히는 순간 RabbitMQ가 큐로 되돌려, 다른 consumer에게 또는 다시 뜬 워커에게 배달한다.
 * <ul>
 *   <li>kill -9: 연결이 그냥 끊긴다. 요청은 redelivered=true로 다시 와서 처음부터 다시 채점된다. 이때 x-delivery-count가
 *       1이 아니라 2로 올 수 있다. 죽은 연결에 consumer가 둘(concurrency 2) 있으면, RabbitMQ가 먼저 끊긴 consumer에게서
 *       돌려받은 요청을 아직 끊긴 줄 모르는 다른 consumer에게 한 번 더 줬다가 다시 돌려받기도 하기 때문이다(RabbitMQ 4.4.1에서
 *       consumer가 하나면 1이었고, 둘이면 때에 따라 1이나 2였다). 그래서 같은 요청을 채점하는 동안 워커를 두 번 kill -9 하면
 *       배달 한도를 넘어 DLQ로 갈 수 있다. DONE을 보낸 직후 ack하기 전에 죽었다면 결과가 두 번 가지만, api는 이미 DONE인 제출을
 *       다시 바꾸지 않는다.</li>
 *   <li>Ctrl+C(터미널의 java -jar), IntelliJ의 Stop, ./gradlew bootRun의 Ctrl+C: 끄는 신호가 JVM과 채점 중인 docker 명령
 *       (docker create, docker start -a)에 함께 간다. 터미널은 프로세스 그룹 전체에, IntelliJ는 프로세스 트리 전체에 SIGINT를
 *       보내고, Gradle은 워커 JVM의 자손 프로세스 모두에, 그다음 JVM에 SIGTERM을 보낸다. 채점이 바로 끊겨 interrupted 결과로
 *       돌아오면 basicNack으로 요청을 돌려놓고 꺼진다. 다만 신호가 언제 닿았느냐에 따라 judge-core가 끊긴 채점인 줄 알아보지
 *       못하기도 한다. 예를 들어 runner가 인사하기 전에 docker start가 0으로 끝나면 시작 실패(SYSTEM_ERROR)로 본다. 그래서
 *       끄는 중(ContextClosedEvent 뒤)에 나온 SYSTEM_ERROR도 보내지 않고 같은 식으로 돌려놓는다. Spring은 이 이벤트를 알린 바로
 *       뒤에 consumer를 거둬들이므로(basicCancel), 돌려놓은 요청은 다른 워커나 다시 켠 워커가 받는다. 정말 SYSTEM_ERROR인
 *       요청이면 그 워커가 결과를 그대로 보내므로 끝없이 돌지 않는다. 다른 판정(AC, WA 등)은 끄는 중에도 보내고 ack한다.</li>
 *   <li>kill &lt;pid&gt;: JVM만 신호를 받는다. docker 명령은 신호를 받지 않으므로 채점은 그대로 이어진다. 새 요청은 그만 받고,
 *       채점 중인 요청이 끝나기를 app.judge.shutdown-timeout(30초)까지 기다린다. 그 안에 끝나면 DONE을 보내고 ack한 뒤 꺼진다.
 *       이때도 SYSTEM_ERROR면 위와 같이 보내지 않고 돌려놓는다. 넘으면 Spring이 채널을 닫고 꺼져 RabbitMQ가 요청을 다시
 *       배달한다(x-delivery-count가 1 는다).</li>
 * </ul>
 * 어느 경우에도 DONE이 확인되기 전에는 ack하지 않으므로, 결과 없이 요청만 사라지는 일은 없다.
 */
@Component
public class JudgeRequestListener {

    private static final Logger log = LoggerFactory.getLogger(JudgeRequestListener.class);

    private final SubmissionJudger submissionJudger;
    private final JudgeResultPublisher resultPublisher;

    /** 워커를 끄기 시작했는지. 끄는 스레드가 켜고 consumer 스레드들이 읽으므로 volatile이다. */
    private volatile boolean closing;

    public JudgeRequestListener(SubmissionJudger submissionJudger, JudgeResultPublisher resultPublisher) {
        this.submissionJudger = submissionJudger;
        this.resultPublisher = resultPublisher;
    }

    /**
     * 워커를 끌 때 Spring이 부른다. Spring은 컨텍스트를 닫을 때 ContextClosedEvent를 먼저 알리고, 그다음에 listener 컨테이너를
     * 멈춘다(consumer를 거둬들이고 채점 중인 요청이 끝나기를 기다린다). 그래서 끄는 동안 끝나는 채점은 모두 이 표시를 본다.
     */
    @EventListener(ContextClosedEvent.class)
    public void onContextClosed() {
        closing = true;
        log.info("Shutting down: a SYSTEM_ERROR from now on goes back to the queue instead of being sent");
    }

    /**
     * 요청 하나를 처리한다. consumer 스레드(로그의 judgeRequests-1, judgeRequests-2)마다 따로 불린다.
     *
     * <p>request는 메시지 본문(JSON)을 이 파라미터의 타입으로 읽은 것이고, message에서는 RabbitMQ가 붙인 배달 정보를 읽고,
     * channel로는 ack를 보낸다. 본문이 JSON이 아니거나 필드가 빠졌으면 이 메서드는 불리지 않는다. 몇 번을 다시 배달해도
     * 읽을 수 없는 메시지라서 Spring AMQP가 다시 넣지 않고 거절(reject, requeue=false)하므로, 그 요청은 곧바로
     * judge.request.dlq로 간다.
     */
    @RabbitListener(id = "judgeRequests", queues = JudgeQueues.REQUEST)
    public void onRequest(JudgeRequestMessage request, Message message, Channel channel) {
        long submissionId = request.submissionId();
        Delivery delivery = Delivery.of(message.getMessageProperties());
        log.info("Submission {}: took a judge request for '{}' ({})", submissionId, request.problemSlug(), delivery);
        try {
            resultPublisher.publishJudging(submissionId);
            JudgeResult result = submissionJudger.judge(request);
            if (result.interrupted()) {
                log.warn("Submission {}: judging was cut off from outside; returning the request without a result",
                        submissionId);
                requeueWithoutCounting(channel, delivery, submissionId);
                return;
            }
            if (closing && result.verdict() == Verdict.SYSTEM_ERROR) {
                // 끄는 신호에 docker가 끊긴 줄 모르게 끝났을 수 있다(클래스 설명의 Ctrl+C). 다른 워커가 다시 채점하게 둔다.
                log.warn("Submission {}: SYSTEM_ERROR while the worker is shutting down ({}); returning the request "
                        + "without a result so that another worker judges it again", submissionId, result.message());
                requeueWithoutCounting(channel, delivery, submissionId);
                return;
            }
            log.info("Submission {}: judged {}", submissionId, result.verdict());
            resultPublisher.publishDone(JudgeResultMessage.done(
                    submissionId, result.verdict(), result.failedCase(), result.maxTimeMs(), result.message()));
            log.info("Submission {}: RabbitMQ confirmed DONE {}", submissionId, result.verdict());
            ack(channel, delivery, submissionId);
        } catch (JudgeResultPublisher.NotConfirmedException e) {
            log.warn("Submission {}: DONE was not confirmed: {}", submissionId, e.getMessage());
            rejectAsFailedDelivery(channel, delivery, submissionId);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Submission {}: interrupted while waiting for the publisher confirm", submissionId);
            rejectAsFailedDelivery(channel, delivery, submissionId);
        } catch (RuntimeException e) {
            log.error("Submission {}: judging failed unexpectedly", submissionId, e);
            rejectAsFailedDelivery(channel, delivery, submissionId);
        }
    }

    private void ack(Channel channel, Delivery delivery, long submissionId) {
        try {
            channel.basicAck(delivery.tag(), false);
            log.info("Submission {}: acked the request", submissionId);
        } catch (IOException | RuntimeException e) {
            // 채널이 이미 닫혔다(워커를 끄는 중이었다 등). RabbitMQ가 요청을 다시 배달하고, 다시 채점한 결과는 api가 버린다.
            log.warn("Submission {}: could not ack the request ({}); RabbitMQ will deliver it again",
                    submissionId, e.toString());
        }
    }

    /** 요청을 큐로 돌려보내며 배달 실패로 센다. 실패가 x-delivery-limit을 넘으면 RabbitMQ가 judge.request.dlq로 옮긴다. */
    private void rejectAsFailedDelivery(Channel channel, Delivery delivery, long submissionId) {
        long failedDeliveries = delivery.failedDeliveries() + 1;
        try {
            channel.basicReject(delivery.tag(), true);
            if (failedDeliveries > JudgeQueues.REQUEST_DELIVERY_LIMIT) {
                log.warn("Submission {}: rejected the request; failed deliveries {} > limit {}, so it moves to {}",
                        submissionId, failedDeliveries, JudgeQueues.REQUEST_DELIVERY_LIMIT, JudgeQueues.REQUEST_DLQ);
            } else {
                log.warn("Submission {}: rejected the request; failed deliveries {} of {} allowed, so it comes again",
                        submissionId, failedDeliveries, JudgeQueues.REQUEST_DELIVERY_LIMIT);
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Submission {}: could not reject the request ({}); RabbitMQ will deliver it again",
                    submissionId, e.toString());
        }
    }

    /** 요청을 큐로 돌려놓되 배달 실패로 세지 않는다(nack). */
    private void requeueWithoutCounting(Channel channel, Delivery delivery, long submissionId) {
        try {
            channel.basicNack(delivery.tag(), false, true);
            log.info("Submission {}: returned the request to the queue (nack; not counted as a failed delivery)",
                    submissionId);
        } catch (IOException | RuntimeException e) {
            log.warn("Submission {}: could not return the request ({}); RabbitMQ will deliver it again",
                    submissionId, e.toString());
        }
    }

    /**
     * 요청 메시지가 이번에 어떻게 배달됐는지. RabbitMQ가 붙여 준 값을 로그에 남겨, 워커를 kill -9 한 뒤 같은 요청이 다시
     * 오는 것을 눈으로 볼 수 있게 한다. 두 헤더는 처음 배달에는 없어서 0으로 둔다.
     *
     * @param tag              이 채널 안에서 이 배달의 번호. ack, reject, nack에 쓴다
     * @param redelivered      전에 consumer에게 간 적이 있으면 true
     * @param failedDeliveries x-delivery-count. ack 없이 돌아온(reject했거나 consumer가 끊긴) 횟수
     * @param acquiredCount    x-acquired-count. 전에 consumer가 가져간 횟수. nack으로 돌려놓은 것까지 센다
     */
    record Delivery(long tag, boolean redelivered, long failedDeliveries, long acquiredCount) {

        static Delivery of(MessageProperties properties) {
            return new Delivery(properties.getDeliveryTag(), Boolean.TRUE.equals(properties.getRedelivered()),
                    countHeader(properties, "x-delivery-count"), countHeader(properties, "x-acquired-count"));
        }

        private static long countHeader(MessageProperties properties, String name) {
            return properties.getHeader(name) instanceof Number count ? count.longValue() : 0;
        }

        @Override
        public String toString() {
            return "redelivered=" + redelivered + ", x-delivery-count=" + failedDeliveries
                    + ", x-acquired-count=" + acquiredCount;
        }
    }
}
