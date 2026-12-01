package com.codingbattle.api.submission;

/**
 * 채점 스레드가 DB에서 읽어 가는 값. {@link SubmissionRepository#findJudgeTarget}가 이 생성자로 바로 만든다.
 *
 * @param problemSlug 문제 폴더 이름
 * @param code        제출한 코드
 */
public record JudgeTarget(String problemSlug, String code) {
}
