package com.codingbattle.api.outbox;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * outbox_events 테이블을 읽고 쓰는 쿼리. 엔티티 없이 SQL을 그대로 쓴다. 하는 일이 넣기, 안 보낸 행 읽기, 보냈다고
 * 표시하기 셋뿐이라 SQL이 더 잘 보인다.
 */
@Repository
public class OutboxRepository {

    private final JdbcClient jdbcClient;
    private final JsonMapper jsonMapper;

    public OutboxRepository(JdbcClient jdbcClient, JsonMapper jsonMapper) {
        this.jdbcClient = jdbcClient;
        this.jsonMapper = jsonMapper;
    }

    /**
     * message를 JSON으로 바꿔 아웃박스에 적는다.
     *
     * <p>아웃박스는 업무 데이터(예: 제출)와 같은 트랜잭션으로 저장해야 의미가 있다. 그래서 MANDATORY로 둔다. 이미 열린
     * 트랜잭션에 참여하고, 트랜잭션 밖에서 부르면 예외를 던진다. 실수로 따로 저장하는 코드를 짜면 바로 드러난다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(OutboxEventType type, long aggregateId, Object message, Instant createdAt) {
        jdbcClient.sql("""
                        INSERT INTO outbox_events (aggregate_id, type, payload, created_at)
                        VALUES (:aggregateId, :type, :payload, :createdAt)""")
                .param("aggregateId", aggregateId)
                .param("type", type.name())
                .param("payload", jsonMapper.writeValueAsString(message))
                .param("createdAt", createdAt)
                .update();
    }

    /** 아직 보내지 않은 행을 먼저 들어온 것부터 limit개까지 읽는다. */
    public List<OutboxEvent> findUnsent(int limit) {
        return jdbcClient.sql("""
                        SELECT id, aggregate_id, type, payload
                        FROM outbox_events
                        WHERE sent_at IS NULL
                        ORDER BY id
                        LIMIT :limit""")
                .param("limit", limit)
                .query((rs, rowNum) -> new OutboxEvent(
                        rs.getLong("id"),
                        rs.getLong("aggregate_id"),
                        OutboxEventType.valueOf(rs.getString("type")),
                        rs.getString("payload")))
                .list();
    }

    /** ids의 행에 보낸 시각을 적는다. 이미 적힌 행은 처음 시각을 그대로 둔다. 바꾼 행 수를 돌려준다. */
    public int markSent(Collection<Long> ids, Instant sentAt) {
        if (ids.isEmpty()) {
            return 0; // IN ()은 SQL 문법 오류다
        }
        return jdbcClient.sql("UPDATE outbox_events SET sent_at = :sentAt WHERE id IN (:ids) AND sent_at IS NULL")
                .param("sentAt", sentAt)
                .param("ids", ids)
                .update();
    }
}
