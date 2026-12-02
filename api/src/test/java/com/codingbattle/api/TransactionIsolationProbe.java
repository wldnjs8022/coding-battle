package com.codingbattle.api;

import com.codingbattle.api.submission.SubmissionJudgedEvent;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 채점 결과를 반영하는 트랜잭션(JudgeResultService)이 실제로 어떤 격리 수준으로 도는지 DB에 물어 기록한다. 대결의 점수
 * 계산이 그 트랜잭션 안에서 돌기 때문에 READ COMMITTED여야 한다(battle.BattleReferee). 애너테이션만 보지 않고 커넥션의 실제
 * 값을 본다.
 */
public class TransactionIsolationProbe {

    private final JdbcTemplate jdbcTemplate;
    private final Map<Long, String> isolationBySubmission = new ConcurrentHashMap<>();

    public TransactionIsolationProbe(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 이벤트는 결과를 쓴 트랜잭션 안에서 나므로, 여기서 쓰는 커넥션도 그 트랜잭션의 것이다. */
    @EventListener
    public void onJudged(SubmissionJudgedEvent event) {
        isolationBySubmission.put(event.submissionId(),
                jdbcTemplate.queryForObject("SELECT @@transaction_isolation", String.class));
    }

    /** 이 제출의 결과를 반영한 트랜잭션의 격리 수준(예: "READ-COMMITTED"). 아직 반영되지 않았으면 null. */
    public String isolationWhenJudged(long submissionId) {
        return isolationBySubmission.get(submissionId);
    }
}
