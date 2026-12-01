package com.codingbattle.judge;

import java.util.Objects;

/**
 * 채점 결과.
 *
 * @param verdict    판정
 * @param failedCase 처음 실패한 테스트케이스 이름(예: "07"). AC, CE, SYSTEM_ERROR면 null
 * @param maxTimeMs  돌린 테스트케이스 중 가장 오래 걸린 실행 시간(ms). 하나도 돌리지 못했으면(CE, SYSTEM_ERROR) null
 * @param message    사람에게 보여 줄 짧은 설명. CE는 컴파일러 출력, RE는 예외 요약, SYSTEM_ERROR는 원인.
 *                   길이는 2KB 이내. 설명할 것이 없으면 null
 */
public record JudgeResult(Verdict verdict, String failedCase, Integer maxTimeMs, String message) {

    public JudgeResult {
        Objects.requireNonNull(verdict, "verdict");
    }
}
