package com.codingbattle.api.battle;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 참가자가 힌트를 연 시각. 단계마다 하나이고, 열지 않았으면 null이다. 글 힌트는 1단계부터 차례로만 열 수 있고, AI 힌트(3단계,
 * 5단계에서 더했다)는 글 힌트를 모두 연 뒤에 한 번 받을 수 있다.
 *
 * <p>몇 개를 열었는지만 세지 않고 시각을 남기는 것은 "정답 제출보다 먼저 연 힌트만 벌점에 넣는다"는 규칙 때문이다
 * ({@link BattleScoring#hintPenalty}). AI 힌트의 시각은 요청한 때가 아니라 답을 받아 적은 때다.
 *
 * @param level1 1단계 글 힌트를 연 시각
 * @param level2 2단계 글 힌트를 연 시각
 * @param ai     AI 힌트를 받아 적은 시각
 */
public record HintOpenings(@Nullable Instant level1, @Nullable Instant level2, @Nullable Instant ai) {

    public static final HintOpenings NONE = new HintOpenings(null, null, null);

    /** AI 힌트의 단계. 글 힌트 다음이다. 대결 소식(HINT_USED)과 힌트(BattleHint)의 level에 이 값이 들어간다. */
    public static final int AI_LEVEL = BattleProperties.HINT_LEVELS + 1;

    /** level단계(1부터) 힌트를 연 시각. 열지 않았으면 null. {@link #AI_LEVEL}은 AI 힌트다. */
    public @Nullable Instant openedAt(int level) {
        return switch (level) {
            case 1 -> level1;
            case 2 -> level2;
            case AI_LEVEL -> ai;
            default -> throw new IllegalArgumentException("No hint level " + level);
        };
    }

    /** 연 글 힌트 수(0~2). 다음에 열 글 힌트의 단계를 정하는 데 쓴다. */
    public int writtenCount() {
        return (level1 != null ? 1 : 0) + (level2 != null ? 1 : 0);
    }

    /** 연 힌트 수(0~3). AI 힌트도 센다. 화면의 "힌트 n개"다. */
    public int count() {
        return writtenCount() + (ai != null ? 1 : 0);
    }
}
