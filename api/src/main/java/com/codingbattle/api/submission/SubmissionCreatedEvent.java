package com.codingbattle.api.submission;

/**
 * 제출을 저장했다는 이벤트. {@link SubmissionService}가 내고, 트랜잭션이 커밋되면 {@link JudgeQueue}가 받는다.
 */
public record SubmissionCreatedEvent(long submissionId) {
}
