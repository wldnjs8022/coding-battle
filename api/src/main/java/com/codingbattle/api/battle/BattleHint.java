package com.codingbattle.api.battle;

/**
 * 연 힌트 하나(web/src/api/types.ts의 BattleHint). POST /api/battles/{id}/hints와 POST /api/battles/{id}/ai-hint의 응답이고,
 * 대결 화면의 myHints에도 들어간다. 본문은 연 사람에게만 간다.
 *
 * @param level          1, 2는 글 힌트, 3({@link HintOpenings#AI_LEVEL})은 AI 힌트
 * @param text           힌트 본문(마크다운)
 * @param penaltySeconds 이 힌트의 벌점(초). 점수에 들어간 정답 제출보다 늦게 연 힌트면 실제 점수에는 더해지지 않는다
 *                       (정답을 제출하고 채점을 기다리는 동안 연 힌트, 그동안 받은 AI 힌트)
 * @param ai             AI가 준 힌트인지. 화면이 "AI 힌트"로 따로 표시한다
 */
public record BattleHint(int level, String text, long penaltySeconds, boolean ai) {

    /** level단계 글 힌트. */
    static BattleHint written(int level, String text, long penaltySeconds) {
        return new BattleHint(level, text, penaltySeconds, false);
    }

    /** AI 힌트. 단계는 늘 {@link HintOpenings#AI_LEVEL}이다. */
    static BattleHint ai(String text, long penaltySeconds) {
        return new BattleHint(HintOpenings.AI_LEVEL, text, penaltySeconds, true);
    }
}
