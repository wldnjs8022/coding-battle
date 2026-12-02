package com.codingbattle.api.outbox;

/**
 * 아직 보내지 않은 아웃박스 행 하나. 릴레이가 읽어서 보낸다.
 *
 * @param id          outbox_events의 id. 보낸 메시지의 messageId("outbox-{id}")가 된다
 * @param aggregateId 이 메시지가 가리키는 것의 id(채점 요청이면 제출 id)
 * @param payload     보낼 JSON 본문. DB에서 읽은 그대로다
 */
public record OutboxEvent(long id, long aggregateId, OutboxEventType type, String payload) {
}
