package com.codingbattle.api.submission;

import com.codingbattle.common.judge.JudgeQueues;
import com.codingbattle.common.judge.JudgeRequestMessage;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

/**
 * judge.request.dlq에서 끝내 채점하지 못한 요청을 받아, 그 제출을 SYSTEM_ERROR로 끝낸다.
 *
 * <p>워커가 채점하다 죽거나(ack하지 않은 채 연결이 끊긴다) 요청을 reject(requeue=true)로 돌려보내면 RabbitMQ는 같은
 * 요청을 다시 배달한다. 돌아온 횟수가 judge.request의 배달 한도({@link JudgeQueues#REQUEST_DELIVERY_LIMIT})를 넘으면
 * 요청을 이 큐로 옮긴다. 워커를 매번 죽이는 코드처럼 몇 번을 다시 해도 끝나지 않는 요청이 큐를 막지 않게 하려는 것이다.
 * 그런 제출이 PENDING이나 JUDGING으로 영원히 남지 않도록 여기서 끝낸다. (RabbitMQ 4는 basic.nack(requeue=true)로 돌아온
 * 메시지는 세지 않는다. 그렇게 돌려보내면 한도에 닿지 않고 끝없이 다시 배달된다.)
 *
 * <p>이 리스너가 예외를 던지면(예: DB에 쓰지 못함) 메시지는 이 큐로 돌아가 다시 배달된다. 이 큐에는 배달 한도가
 * 없으므로({@link JudgeQueues#all()}) 몇 번을 실패해도 버려지지 않고, DB가 돌아오면 그 제출을 끝낸다. 본문을 읽을 수
 * 없는 메시지는 몇 번을 다시 받아도 똑같이 실패하므로 Spring AMQP가 돌려보내지 않고 거절하며, 이 큐에는 옮길 곳이 없어
 * 그대로 사라진다(어느 제출인지도 알 수 없다).
 */
@Component
public class JudgeRequestDeadLetterListener {

    private static final Logger log = LoggerFactory.getLogger(JudgeRequestDeadLetterListener.class);

    private final JudgeResultService judgeResultService;

    public JudgeRequestDeadLetterListener(JudgeResultService judgeResultService) {
        this.judgeResultService = judgeResultService;
    }

    /**
     * @param deaths x-death 헤더. RabbitMQ가 메시지를 데드레터로 옮길 때마다 남기는 기록으로, 어느 큐에서(queue) 왜(reason.
     *               배달 한도를 넘었으면 delivery_limit) 몇 번(count) 옮겼는지가 들어 있다
     */
    @RabbitListener(queues = JudgeQueues.REQUEST_DLQ)
    public void onDeadLetter(
            JudgeRequestMessage request, @Header(name = "x-death", required = false) List<Map<String, ?>> deaths) {
        log.warn("Judge request for submission {} was dead-lettered; ending it as SYSTEM_ERROR. x-death={}",
                request.submissionId(), deaths);
        judgeResultService.giveUp(request.submissionId());
    }
}
