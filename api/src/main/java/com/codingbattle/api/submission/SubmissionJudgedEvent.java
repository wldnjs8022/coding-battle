package com.codingbattle.api.submission;

import com.codingbattle.common.judge.Verdict;

/**
 * 제출의 채점 결과가 처음으로 반영됐다는 이벤트. 결과를 쓴 조건부 UPDATE가 1행을 바꿨을 때만 {@link JudgeResultService}가
 * 낸다. 같은 결과가 큐로 여러 번 와도 이 이벤트는 한 번만 난다.
 *
 * <p>2단계에서는 받는 곳이 없다. 3단계에서 대결 점수 계산과 WebSocket 알림이 여기에 붙는다. 결과를 쓴 트랜잭션 안에서
 * 나므로 {@code @EventListener}로 받아 DB를 바꾸면 결과와 함께 커밋되거나 함께 롤백된다. 커밋된 뒤에만 해야 하는
 * 일(화면에 알리기)은 {@code @TransactionalEventListener}로 받는다.
 *
 * @param verdict 반영된 판정. 여러 번 실패해 채점을 끝내지 못한 제출이면 SYSTEM_ERROR다
 */
public record SubmissionJudgedEvent(long submissionId, Verdict verdict) {
}
