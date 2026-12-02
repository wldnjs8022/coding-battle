package com.codingbattle.common.judge;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 채점에 쓰는 RabbitMQ 큐의 이름과 인자. api와 워커가 둘 다 이 값으로 큐를 선언한다. 먼저 뜬 쪽이 큐를 만들고, 나중에 뜬
 * 쪽은 같은 큐가 있는지 확인만 한다. 인자가 하나라도 다르면 RabbitMQ가 선언을 거절(PRECONDITION_FAILED)하므로 한곳에
 * 모아 둔다.
 *
 * <p>메시지는 모두 기본 교환기(이름이 빈 문자열인 direct exchange)로 보낸다. 기본 교환기는 라우팅 키와 이름이 같은 큐에
 * 메시지를 넣어 주므로, 교환기를 따로 만들지 않고 큐 이름을 라우팅 키로 쓴다.
 *
 * <p>큐는 모두 quorum queue다. 메시지를 디스크에 남기고, 배달에 실패한 횟수를 세어 너무 많이 실패한 메시지를 데드레터
 * 큐(DLQ)로 옮길 수 있다.
 */
public final class JudgeQueues {

    /** 채점 요청({@link JudgeRequestMessage}). api의 아웃박스 릴레이가 보내고 워커가 받는다. */
    public static final String REQUEST = "judge.request";
    /** 채점 소식({@link JudgeResultMessage}). 워커가 보내고 api가 받는다. */
    public static final String RESULT = "judge.result";
    /** 여러 번 배달해도 끝내지 못한 채점 요청. api가 받아 그 제출을 SYSTEM_ERROR로 끝낸다. */
    public static final String REQUEST_DLQ = "judge.request.dlq";
    /** api가 여러 번 받아도 반영하지 못한 채점 소식(형식이 틀렸거나 DB에 쓰지 못했다). 사람이 관리 화면에서 들여다본다. */
    public static final String RESULT_DLQ = "judge.result.dlq";

    /**
     * judge.request의 x-delivery-limit. consumer에게 간 메시지가 ack 없이 돌아오면 RabbitMQ가 실패 횟수(x-delivery-count)를
     * 하나 올리고, 그 횟수가 이 값을 넘는 순간 메시지를 DLQ로 옮긴다. 2면 처음 배달까지 모두 3번 시도한다.
     *
     * <p>RabbitMQ 4.4.1에서 재 보니 실패로 세는 것은 consumer가 reject(requeue=true)로 돌려보냈을 때와, ack하지 않은 채
     * 채널이나 연결이 끊겼을 때(consumer가 죽었다)뿐이다. nack(requeue=true)으로 돌려보낸 메시지는 세지 않는다
     * (x-acquired-count만 오른다). 계속 실패하는 요청을 nack으로 돌려보내면 DLQ에 닿지 않고 끝없이 다시 배달된다.
     */
    public static final int REQUEST_DELIVERY_LIMIT = 2;
    /** judge.result의 x-delivery-limit. api가 DB에 쓰지 못해 돌려보낸 소식도 이만큼 넘게 실패하면 DLQ로 옮긴다. */
    public static final int RESULT_DELIVERY_LIMIT = 10;

    /**
     * 데드레터 큐의 x-delivery-limit. -1은 한도를 두지 않는다는 뜻이다. 적지 않으면 RabbitMQ 4는 quorum queue에 기본 한도
     * 20을 두고, 21번째 실패에서 메시지를 버린다(데드레터 큐에는 다시 옮길 곳을 두지 않았다). 4.4.1에서 재 보니 기본값인
     * 큐는 21번째에 메시지가 사라졌고, -1인 큐는 40번을 돌려보내도 남아 있었다. 그래서 judge.request.dlq를 받는 api가
     * DB에 쓰지 못해 계속 실패해도, 그 요청을 버리지 않고 DB가 돌아올 때까지 다시 받는다.
     */
    private static final int NO_DELIVERY_LIMIT = -1;

    private JudgeQueues() {
    }

    /**
     * 선언할 큐 전부. 키는 큐 이름, 값은 큐 인자다. 데드레터 큐를 먼저 둔다.
     *
     * <p>데드레터 전략은 at-least-once다. 기본값(at-most-once)은 DLQ로 옮기다 실패하면 메시지를 버리지만, at-least-once는
     * DLQ가 받았다고 확인할 때까지 원래 큐에 남겨 둔다. 이 전략은 x-overflow가 reject-publish여야 쓸 수 있다(큐 길이
     * 제한을 두지 않으므로 넘칠 일은 없다).
     */
    public static Map<String, Map<String, Object>> all() {
        Map<String, Map<String, Object>> queues = new LinkedHashMap<>();
        queues.put(REQUEST_DLQ, Map.of("x-queue-type", "quorum", "x-delivery-limit", NO_DELIVERY_LIMIT));
        queues.put(RESULT_DLQ, Map.of("x-queue-type", "quorum", "x-delivery-limit", NO_DELIVERY_LIMIT));
        queues.put(REQUEST, withDeadLetterQueue(REQUEST_DLQ, REQUEST_DELIVERY_LIMIT));
        queues.put(RESULT, withDeadLetterQueue(RESULT_DLQ, RESULT_DELIVERY_LIMIT));
        return queues;
    }

    private static Map<String, Object> withDeadLetterQueue(String deadLetterQueue, int deliveryLimit) {
        return Map.of(
                "x-queue-type", "quorum",
                "x-delivery-limit", deliveryLimit,
                "x-dead-letter-exchange", "",
                "x-dead-letter-routing-key", deadLetterQueue,
                "x-dead-letter-strategy", "at-least-once",
                "x-overflow", "reject-publish");
    }
}
