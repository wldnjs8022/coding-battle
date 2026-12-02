package com.codingbattle.api.outbox;

import com.codingbattle.common.judge.JudgeQueues;

/**
 * 아웃박스에 적는 메시지의 종류. 이름이 outbox_events.type 열에 그대로 들어가고, 릴레이는 종류마다 정해진 큐로 보낸다.
 */
public enum OutboxEventType {

    /** 채점 요청({@link com.codingbattle.common.judge.JudgeRequestMessage}). aggregate_id는 제출 id다. */
    JUDGE_REQUESTED(JudgeQueues.REQUEST);

    private final String queue;

    OutboxEventType(String queue) {
        this.queue = queue;
    }

    /** 이 종류의 메시지를 넣을 큐. 기본 교환기로 보내므로 큐 이름이 곧 라우팅 키다. */
    public String queue() {
        return queue;
    }
}
