package com.codingbattle.worker;

import com.codingbattle.common.judge.JudgeQueues;
import com.codingbattle.common.judge.JudgeResultMessage;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * 채점 소식({@link JudgeResultMessage})을 judge.result 큐로 보낸다. 큐 이름을 라우팅 키로 해서 기본 교환기("")로 보낸다.
 */
@Component
public class JudgeResultPublisher {

    private static final Logger log = LoggerFactory.getLogger(JudgeResultPublisher.class);

    /** DONE을 보낸 뒤 RabbitMQ의 확인(publisher confirm)을 기다리는 최대 시간. 평소에는 몇 ms 안에 온다. */
    static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(10);

    private final RabbitTemplate rabbitTemplate;

    public JudgeResultPublisher(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    /**
     * 채점을 시작했다는 소식을 보낸다. 확인을 기다리지 않고, 보내지 못해도 로그만 남긴다. 이 소식은 화면에 "채점 중"을
     * 보여 줄 뿐이라, 잃어버려도 DONE이 도착하면 결과는 똑같이 반영된다.
     */
    public void publishJudging(long submissionId) {
        try {
            rabbitTemplate.convertAndSend("", JudgeQueues.RESULT, JudgeResultMessage.judging(submissionId));
            log.info("Submission {}: sent JUDGING", submissionId);
        } catch (AmqpException e) {
            log.warn("Submission {}: could not send JUDGING ({}); judging anyway", submissionId, e.toString());
        }
    }

    /**
     * 채점 결과(DONE)를 보내고, RabbitMQ가 judge.result 큐에 넣었다고 확인할 때까지 기다린다. 확인을 받지 못하면 예외를
     * 던진다. 그때 부른 쪽은 요청을 ack하지 말아야 한다. 결과가 정말로 사라졌을 수 있기 때문이다.
     *
     * <p>확인을 못 받았다고 결과가 꼭 사라진 것은 아니다(확인만 늦었을 수 있다). 그래도 요청을 다시 채점하게 두는 편이
     * 안전하다. 결과가 두 번 가는 것은 api가 걸러 내지만, 결과 없이 요청만 사라지면 그 제출은 api를 다시 켜기 전까지 채점
     * 중으로 남는다(api가 뜰 때 UnfinishedSubmissionResender가 요청을 다시 보낸다).
     *
     * @throws NotConfirmedException 시간 안에 확인이 오지 않았거나, RabbitMQ가 거절(nack)했거나, 넣을 큐가 없어 돌려보냈다
     * @throws InterruptedException  확인을 기다리는 동안 스레드가 인터럽트됐다
     */
    public void publishDone(JudgeResultMessage result) throws NotConfirmedException, InterruptedException {
        CorrelationData correlation = new CorrelationData();
        rabbitTemplate.convertAndSend("", JudgeQueues.RESULT, result, correlation);
        CorrelationData.Confirm confirm;
        try {
            confirm = correlation.getFuture().get(CONFIRM_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new NotConfirmedException("no publisher confirm within " + CONFIRM_TIMEOUT.toSeconds() + "s");
        } catch (ExecutionException e) {
            throw new NotConfirmedException("publisher confirm failed: " + e.getCause());
        }
        // 넣을 큐가 없으면 RabbitMQ는 메시지를 버리고도 confirm은 ack로 보낸다. 그래서 돌려받았는지(return)를 먼저 본다.
        // Spring AMQP는 돌려받은 메시지를 confirm보다 먼저 CorrelationData에 채워 둔다.
        ReturnedMessage returned = correlation.getReturned();
        if (returned != null) {
            throw new NotConfirmedException("returned by RabbitMQ (" + returned.getReplyCode() + " "
                    + returned.getReplyText() + "); is the " + JudgeQueues.RESULT + " queue missing?");
        }
        if (!confirm.ack()) {
            throw new NotConfirmedException("nacked by RabbitMQ: " + confirm.reason());
        }
    }

    /** 보낸 결과를 RabbitMQ가 받았다고 확인해 주지 않았다. */
    public static class NotConfirmedException extends Exception {

        NotConfirmedException(String message) {
            super(message);
        }
    }
}
