package com.codingbattle.api.submission;

import com.codingbattle.common.judge.Verdict;
import java.time.Instant;

/**
 * 제출 목록의 한 줄. 코드와 설명(message)은 상세 조회에서만 준다.
 * {@link SubmissionRepository#findRecentSummaries}가 이 생성자로 바로 만든다.
 */
public record SubmissionSummaryResponse(
        long id,
        String problemSlug,
        SubmissionStatus status,
        Verdict verdict,
        String failedCase,
        Integer timeMs,
        Instant submittedAt,
        Instant judgedAt) {
}
