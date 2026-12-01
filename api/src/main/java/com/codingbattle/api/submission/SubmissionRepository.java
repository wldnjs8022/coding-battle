package com.codingbattle.api.submission;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/**
 * 제출을 읽는 쿼리. 상태를 바꾸는 UPDATE는 {@link SubmissionStatusUpdater}에 따로 모아 두었다.
 */
public interface SubmissionRepository extends JpaRepository<Submission, Long> {

    /** userId가 낸 제출이면 문제와 함께 읽는다. 다른 사람의 제출이면 빈 값이다. */
    @Query("SELECT s FROM Submission s JOIN FETCH s.problem WHERE s.id = :id AND s.user.id = :userId")
    Optional<Submission> findByIdAndUserId(long id, long userId);

    /**
     * userId가 problemId에 낸 제출을 최근 것부터 limit개 읽는다. 목록에는 코드가 필요 없으므로 엔티티 대신 필요한
     * 열만 골라 응답을 바로 만든다. 코드는 하나에 64KB까지라 20개를 모두 읽으면 1MB가 넘을 수 있다.
     */
    @Query("""
            SELECT new com.codingbattle.api.submission.SubmissionSummaryResponse(
                s.id, s.problem.slug, s.status, s.verdict, s.failedCase, s.timeMs, s.submittedAt, s.judgedAt)
            FROM Submission s
            WHERE s.user.id = :userId AND s.problem.id = :problemId
            ORDER BY s.submittedAt DESC, s.id DESC""")
    List<SubmissionSummaryResponse> findRecentSummaries(long userId, long problemId, Limit limit);

    /**
     * 채점에 필요한 값만 읽는다. 채점 스레드는 트랜잭션 밖에서 돌아서 엔티티의 LAZY 연관(문제)을 건드리면 안 되는데,
     * 엔티티 대신 값만 받으면 그럴 일이 아예 없다.
     */
    @Query("SELECT new com.codingbattle.api.submission.JudgeTarget(s.problem.slug, s.code) FROM Submission s WHERE s.id = :id")
    Optional<JudgeTarget> findJudgeTarget(long id);
}
