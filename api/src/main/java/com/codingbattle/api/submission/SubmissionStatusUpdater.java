package com.codingbattle.api.submission;

import com.codingbattle.common.judge.JudgeResultMessage;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 제출의 상태를 바꾸는 UPDATE를 모아 둔 곳. 모두 "기대한 상태일 때만 바꾼다"는 조건부 UPDATE다.
 *
 * <p>왜 조건부인가: 채점 소식은 워커가 RabbitMQ로 보낸다. RabbitMQ는 메시지를 "적어도 한 번" 배달하므로 같은 소식이 두 번
 * 올 수 있다. 워커가 결과를 보낸 뒤 ack하기 전에 죽으면 RabbitMQ가 요청을 다시 배달하고, 워커는 다시 채점해서 결과를 또
 * 보낸다. JUDGING과 DONE의 순서가 뒤바뀌어 올 수도 있고, 여러 번 실패한 요청을 끝내는 DLQ 처리도 같은 제출을 바꾸려 한다.
 * WHERE에 기대한 상태를 넣으면 DB가 행을 잠근 채 "비교하고 바꾸기"를 한 번에 하므로, 먼저 온 쪽만 1행을 바꾸고 늦게 온
 * 쪽은 0행을 받는다. 그래서 두 번째 DONE은 처음 결과를 덮어쓰지 못하고, 늦게 온 JUDGING은 끝난 제출을 되돌리지 못한다.
 * 같은 소식을 몇 번 받아도 한 번 받은 것과 같다(멱등).
 *
 * <p>메서드마다 트랜잭션을 연다. 트랜잭션 밖에서 불러도 커넥션의 autocommit 설정과 상관없이 UPDATE가 커밋된다. 이미
 * 트랜잭션 안에서 부르면 그 트랜잭션에 참여한다.
 */
@Repository
@Transactional
public class SubmissionStatusUpdater {

    private final JdbcClient jdbcClient;

    public SubmissionStatusUpdater(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /** PENDING이면 JUDGING으로 바꾸고 true를 돌려준다. 다른 상태면(이미 JUDGING이거나 DONE) 아무것도 바꾸지 않고 false다. */
    public boolean startJudging(long submissionId) {
        int updated = jdbcClient.sql("UPDATE submissions SET status = 'JUDGING' WHERE id = :id AND status = 'PENDING'")
                .param("id", submissionId)
                .update();
        return updated == 1;
    }

    /**
     * 아직 DONE이 아니면 채점 결과를 쓰고 DONE으로 바꾼 뒤 true를 돌려준다. 이미 DONE이면 아무것도 바꾸지 않고 false다.
     *
     * <p>PENDING이어도 쓴다. JUDGING 소식이 DONE보다 늦게 오거나 아예 오지 않을 수 있기 때문이다.
     *
     * @param result DONE 소식. 결과(verdict 등)를 이 값에서 읽는다
     */
    public boolean finish(JudgeResultMessage result, Instant judgedAt) {
        if (result.status() != JudgeResultMessage.Status.DONE) {
            throw new IllegalArgumentException("Only a DONE result can finish a submission: " + result);
        }
        int updated = jdbcClient.sql("""
                        UPDATE submissions
                        SET status = 'DONE', verdict = :verdict, failed_case = :failedCase, time_ms = :timeMs,
                            message = :message, judged_at = :judgedAt
                        WHERE id = :id AND status <> 'DONE'""")
                .param("verdict", result.verdict().name())
                .param("failedCase", result.failedCase())
                .param("timeMs", result.timeMs())
                .param("message", result.message())
                .param("judgedAt", judgedAt)
                .param("id", result.submissionId())
                .update();
        return updated == 1;
    }
}
