package com.codingbattle.api.submission;

import com.codingbattle.common.judge.Verdict;
import java.time.Instant;

/**
 * 제출 하나의 전부. verdict, timeMs, judgedAt은 DONE이 되기 전까지 null이다.
 *
 * @param failedCase 처음 틀린 테스트케이스 이름(예: "07"). 맞았거나 컴파일 에러처럼 실행하지 못했으면 null
 * @param timeMs     가장 오래 걸린 테스트케이스의 실행 시간(ms). CE, SYSTEM_ERROR처럼 테스트를 하나도 돌리지 못했으면 null
 * @param message    컴파일 에러 내용처럼 판정에 덧붙이는 설명. 없으면 null
 */
public record SubmissionDetailResponse(
        long id,
        String problemSlug,
        SubmissionStatus status,
        Verdict verdict,
        String failedCase,
        Integer timeMs,
        String message,
        String code,
        Instant submittedAt,
        Instant judgedAt) {

    /** submission의 문제(problem)를 읽으므로, 문제를 함께 읽어 온 제출이나 트랜잭션 안에서만 부른다. */
    public static SubmissionDetailResponse from(Submission submission) {
        return new SubmissionDetailResponse(
                submission.getId(),
                submission.getProblem().getSlug(),
                submission.getStatus(),
                submission.getVerdict(),
                submission.getFailedCase(),
                submission.getTimeMs(),
                submission.getMessage(),
                submission.getCode(),
                submission.getSubmittedAt(),
                submission.getJudgedAt());
    }
}
