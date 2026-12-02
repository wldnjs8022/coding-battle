package com.codingbattle.common.judge;

import java.util.Objects;

/**
 * 워커가 {@link JudgeQueues#RESULT} 큐로 보내는 채점 소식. 요청 하나에 두 번 보낸다.
 *
 * <ol>
 *   <li>{@link Status#JUDGING}: 채점을 시작했다. api는 제출이 아직 PENDING일 때만 JUDGING으로 바꾼다.</li>
 *   <li>{@link Status#DONE}: 채점이 끝났다. api는 제출이 아직 DONE이 아닐 때만 결과를 쓴다.</li>
 * </ol>
 *
 * <p>두 소식의 순서가 뒤바뀌거나 같은 소식이 두 번 와도 결과는 같다. api가 둘 다 "기대한 상태일 때만 바꾸는" 조건부
 * UPDATE로 받기 때문이다. 늦게 온 JUDGING은 이미 DONE인 제출을 되돌리지 못하고, 두 번째 DONE은 아무것도 바꾸지 못한다.
 *
 * @param submissionId 제출 번호({@link JudgeRequestMessage#submissionId()})
 * @param status       JUDGING 또는 DONE
 * @param verdict      판정. DONE일 때만 있다
 * @param failedCase   처음 실패한 테스트케이스 이름(예: "07"). 맞았거나 테스트를 돌리지 못했으면 null
 * @param timeMs       가장 오래 걸린 테스트의 실행 시간(ms). 테스트를 하나도 돌리지 못했으면(CE, SYSTEM_ERROR) null
 * @param message      컴파일 에러 내용처럼 판정에 덧붙이는 설명. 없으면 null
 */
public record JudgeResultMessage(
        long submissionId, Status status, Verdict verdict, String failedCase, Integer timeMs, String message) {

    /** 이 소식을 받은 api가 제출을 어떤 상태로 바꾸려 하는지 */
    public enum Status {
        /** 워커가 채점을 시작했다. */
        JUDGING,
        /** 채점이 끝났다. verdict가 있다. */
        DONE
    }

    public JudgeResultMessage {
        Objects.requireNonNull(status, "status");
        if ((status == Status.DONE) != (verdict != null)) {
            throw new IllegalArgumentException(
                    "verdict must be present exactly when status is DONE (status=" + status + ", verdict=" + verdict + ")");
        }
    }

    /** 채점을 시작했다는 소식 */
    public static JudgeResultMessage judging(long submissionId) {
        return new JudgeResultMessage(submissionId, Status.JUDGING, null, null, null, null);
    }

    /** 채점 결과 */
    public static JudgeResultMessage done(
            long submissionId, Verdict verdict, String failedCase, Integer timeMs, String message) {
        return new JudgeResultMessage(
                submissionId, Status.DONE, Objects.requireNonNull(verdict, "verdict"), failedCase, timeMs, message);
    }
}
