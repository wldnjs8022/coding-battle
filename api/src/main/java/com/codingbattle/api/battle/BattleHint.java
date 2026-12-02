package com.codingbattle.api.battle;

/**
 * 연 힌트 하나(web/src/api/types.ts의 BattleHint). POST /api/battles/{id}/hints의 응답이고, 대결 화면의 myHints에도 들어간다.
 *
 * @param level          1 또는 2
 * @param text           힌트 본문(마크다운)
 * @param penaltySeconds 이 힌트의 벌점(초). 점수에 들어간 정답 제출보다 늦게 연 힌트면 실제 점수에는 더해지지 않는다
 *                       (정답을 제출하고 채점을 기다리는 동안 연 힌트)
 */
public record BattleHint(int level, String text, long penaltySeconds) {
}
