package com.codingbattle.judge;

import com.codingbattle.common.judge.Verdict;
import java.util.Objects;

/**
 * 채점 결과.
 *
 * @param verdict     판정
 * @param failedCase  처음 실패한 테스트케이스 이름(예: "07"). AC, CE, SYSTEM_ERROR면 null
 * @param maxTimeMs   돌린 테스트케이스 중 가장 오래 걸린 실행 시간(ms). 하나도 돌리지 못했으면(CE, SYSTEM_ERROR) null
 * @param message     사람에게 보여 줄 짧은 설명. CE는 컴파일러 출력, RE는 예외 요약, SYSTEM_ERROR는 원인.
 *                    길이는 2KB 이내. 설명할 것이 없으면 null
 * @param interrupted 바깥에서 채점을 끊었으면 true다. 판정은 SYSTEM_ERROR "채점이 중단됐어요."지만, 코드를 끝까지 채점하지
 *                    못했을 뿐 제출한 코드의 잘못도, 채점기의 고장도 아니다. 채점을 부른 스레드가 인터럽트됐거나, 서버를 끄는
 *                    신호(Ctrl+C, IntelliJ의 Stop, bootRun을 끄는 Gradle의 SIGTERM)가 docker create나 docker start에도 가서
 *                    채점이 끊긴 경우다. 신호는 docker의 종료 코드로 알아본다. 130, 143이면 언제든, 0이면 runner가 인사한 뒤일
 *                    때만 끊긴 것으로 본다. 인사 전에 0으로 끝난 것은 잘못된 이미지일 수도 있어서 false다(JudgeSession 참고).
 *                    이 값으로 "다시 채점하면 되는 결과"를 알아본다. 2단계의 워커는 이런 결과를 api에 보내지 않고 요청을 큐에
 *                    돌려놓아, 다른 워커나 다시 뜬 워커가 처음부터 채점하게 한다.
 */
public record JudgeResult(Verdict verdict, String failedCase, Integer maxTimeMs, String message, boolean interrupted) {

    public JudgeResult {
        Objects.requireNonNull(verdict, "verdict");
        if (interrupted && verdict != Verdict.SYSTEM_ERROR) {
            throw new IllegalArgumentException("an interrupted judgment must be SYSTEM_ERROR, got " + verdict);
        }
    }

    /** 끊기지 않고 끝난 채점의 결과. */
    public JudgeResult(Verdict verdict, String failedCase, Integer maxTimeMs, String message) {
        this(verdict, failedCase, maxTimeMs, message, false);
    }
}
