package com.codingbattle.api.submission;

/**
 * 제출을 받았다는 응답. 채점은 따로 돌고, 결과는 GET /api/submissions/{id}로 본다.
 *
 * @param status 늘 PENDING. 응답을 받을 즈음 실제 상태는 이미 바뀌었을 수 있다
 */
public record SubmitResponse(long id, SubmissionStatus status) {
}
