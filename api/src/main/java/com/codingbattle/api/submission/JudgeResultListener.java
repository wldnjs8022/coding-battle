package com.codingbattle.api.submission;

import com.codingbattle.common.judge.JudgeQueues;
import com.codingbattle.common.judge.JudgeResultMessage;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * judge.result 큐에서 워커가 보낸 채점 소식을 받는다.
 *
 * <p>ack는 리스너 컨테이너의 기본 동작에 맡긴다.
 * <ul>
 *   <li>메서드가 정상으로 끝나야 ack한다. 반영하다 api가 죽으면 메시지는 큐에 남아 있다가 다시 배달된다.</li>
 *   <li>예외를 던지면(DB에 쓰지 못함 등) 메시지를 큐로 돌려보낸다(reject, requeue=true). 계속 실패하면 judge.result의
 *       배달 한도({@link JudgeQueues#RESULT_DELIVERY_LIMIT})를 넘는 순간 RabbitMQ가 judge.result.dlq로 옮긴다. 한도가
 *       10이면 처음 배달까지 11번 실패한 뒤다.</li>
 *   <li>JSON으로 읽을 수 없거나 계약에 맞지 않는 메시지(예: DONE인데 verdict가 없다)는 몇 번을 다시 받아도 똑같이
 *       실패한다. 그래서 돌려보내지 않고 거절(reject)하며, 거절한 메시지는 곧바로 judge.result.dlq로 간다.</li>
 * </ul>
 *
 * <p>본문은 매개변수 타입(JudgeResultMessage)으로 읽는다. 보낸 쪽이 __TypeId__ 헤더를 붙이지 않아도 되고,
 * content_type이 application/json이기만 하면 관리 화면에서 손으로 보낸 메시지도 받는다.
 */
@Component
public class JudgeResultListener {

    private final JudgeResultService judgeResultService;

    public JudgeResultListener(JudgeResultService judgeResultService) {
        this.judgeResultService = judgeResultService;
    }

    @RabbitListener(queues = JudgeQueues.RESULT)
    public void onResult(JudgeResultMessage result) {
        judgeResultService.apply(result);
    }
}
