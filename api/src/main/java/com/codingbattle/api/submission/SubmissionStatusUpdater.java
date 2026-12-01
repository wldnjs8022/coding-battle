package com.codingbattle.api.submission;

import com.codingbattle.judge.JudgeResult;
import com.codingbattle.judge.Verdict;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 제출의 상태를 바꾸는 UPDATE를 모아 둔 곳. 모두 "기대한 상태일 때만 바꾼다"는 조건부 UPDATE다.
 *
 * <p>왜 조건부인가: 한 제출의 상태를 바꾸려는 곳이 여럿이다(채점 스레드, 대기열이 가득 찼을 때, 서버가 다시 뜰 때의 복구).
 * WHERE에 기대한 상태를 넣으면 DB가 행을 잠근 채 "비교하고 바꾸기"를 한 번에 하므로, 먼저 온 쪽만 1행을 바꾸고 늦게 온
 * 쪽은 0행을 받는다. 그래서 늦게 도착한 결과가 이미 DONE인 결과를 덮어쓰지 않고, 같은 결과를 두 번 써도 한 번 쓴 것과
 * 같다. 2단계에서 큐가 같은 채점 결과를 두 번 배달해도 안전하게 받는 방법(멱등한 결과 저장)이 바로 이것이다.
 *
 * <p>메서드마다 트랜잭션을 연다. 채점 스레드처럼 트랜잭션 밖에서 불러도 커넥션의 autocommit 설정과 상관없이 UPDATE가
 * 커밋된다. 이미 트랜잭션 안에서 부르면 그 트랜잭션에 참여한다.
 */
@Repository
@Transactional
public class SubmissionStatusUpdater {

    private final JdbcClient jdbcClient;

    public SubmissionStatusUpdater(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /** PENDING이면 JUDGING으로 바꾸고 true를 돌려준다. 다른 상태면 아무것도 바꾸지 않고 false다. */
    public boolean startJudging(long submissionId) {
        int updated = jdbcClient.sql("UPDATE submissions SET status = 'JUDGING' WHERE id = :id AND status = 'PENDING'")
                .param("id", submissionId)
                .update();
        return updated == 1;
    }

    /** JUDGING이면 채점 결과를 쓰고 DONE으로 바꾼 뒤 true를 돌려준다. 다른 상태면 false다. */
    public boolean finishJudging(long submissionId, JudgeResult result, Instant judgedAt) {
        return finish(submissionId, SubmissionStatus.JUDGING, result, judgedAt);
    }

    /** 아직 채점을 시작하지 않은(PENDING) 제출을 SYSTEM_ERROR로 끝낸다. 바꿨으면 true다. */
    public boolean failPending(long submissionId, String message, Instant judgedAt) {
        JudgeResult systemError = new JudgeResult(Verdict.SYSTEM_ERROR, null, null, message);
        return finish(submissionId, SubmissionStatus.PENDING, systemError, judgedAt);
    }

    /** submittedBefore보다 먼저 들어와 아직 끝나지 않은(PENDING, JUDGING) 제출을 모두 SYSTEM_ERROR로 끝낸다. 바꾼 개수를 돌려준다. */
    public int failUnfinished(Instant submittedBefore, String message, Instant judgedAt) {
        return jdbcClient.sql("""
                        UPDATE submissions
                        SET status = 'DONE', verdict = 'SYSTEM_ERROR', message = :message, judged_at = :judgedAt
                        WHERE status IN ('PENDING', 'JUDGING') AND submitted_at < :submittedBefore""")
                .param("message", message)
                .param("judgedAt", judgedAt)
                .param("submittedBefore", submittedBefore)
                .update();
    }

    private boolean finish(long submissionId, SubmissionStatus expected, JudgeResult result, Instant judgedAt) {
        int updated = jdbcClient.sql("""
                        UPDATE submissions
                        SET status = 'DONE', verdict = :verdict, failed_case = :failedCase, time_ms = :timeMs,
                            message = :message, judged_at = :judgedAt
                        WHERE id = :id AND status = :expected""")
                .param("verdict", result.verdict().name())
                .param("failedCase", result.failedCase())
                .param("timeMs", result.maxTimeMs())
                .param("message", result.message())
                .param("judgedAt", judgedAt)
                .param("id", submissionId)
                .param("expected", expected.name())
                .update();
        return updated == 1;
    }
}
