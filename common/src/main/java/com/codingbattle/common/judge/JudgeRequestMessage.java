package com.codingbattle.common.judge;

import java.util.Objects;

/**
 * 채점 요청. api가 제출을 저장하는 트랜잭션에서 이 메시지의 JSON을 아웃박스(outbox_events)에 함께 저장하고, 아웃박스
 * 릴레이가 {@link JudgeQueues#REQUEST} 큐로 보낸다. 워커는 DB에 접근하지 않으므로 채점에 필요한 것을 모두 여기에 담는다.
 * 테스트케이스는 담지 않는다. 워커가 같은 problems/ 폴더에서 읽는다.
 *
 * <p>같은 요청이 두 번 올 수 있다. 릴레이가 보낸 뒤 보냈다는 표시(sent_at)를 남기기 전에 죽었거나, 워커가 채점하다 죽어
 * RabbitMQ가 다시 배달했거나, api가 다시 뜨면서 끝나지 않은 제출의 요청을 다시 보낸 경우다(api의
 * UnfinishedSubmissionResender). 워커는 그때마다 다시 채점하고, api는 결과를 여러 번 받아도 한 번만 반영한다.
 *
 * @param submissionId 제출 번호. 결과 메시지({@link JudgeResultMessage})가 이 번호로 돌아온다
 * @param problemSlug  문제 폴더 이름
 * @param testsetHash  api가 시작할 때 problems/에서 읽어 DB에 둔 테스트케이스 해시. 워커가 읽은 폴더의 해시와 다르면
 *                     그사이 테스트케이스가 바뀐 것이므로 채점하지 않는다
 * @param code         제출한 Java 코드
 */
public record JudgeRequestMessage(long submissionId, String problemSlug, String testsetHash, String code) {

    public JudgeRequestMessage {
        Objects.requireNonNull(problemSlug, "problemSlug");
        Objects.requireNonNull(testsetHash, "testsetHash");
        Objects.requireNonNull(code, "code");
    }
}
