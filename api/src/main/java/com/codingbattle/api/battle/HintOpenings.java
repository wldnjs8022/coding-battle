package com.codingbattle.api.battle;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 참가자가 힌트를 연 시각. 단계마다 하나이고, 열지 않았으면 null이다. 힌트는 1단계부터 차례로만 열 수 있다.
 *
 * <p>몇 개를 열었는지만 세지 않고 시각을 남기는 것은 "정답 제출보다 먼저 연 힌트만 벌점에 넣는다"는 규칙 때문이다
 * ({@link BattleScoring#hintPenalty}).
 */
public record HintOpenings(@Nullable Instant level1, @Nullable Instant level2) {

    public static final HintOpenings NONE = new HintOpenings(null, null);

    /** level단계(1부터) 힌트를 연 시각. 열지 않았으면 null. */
    public @Nullable Instant openedAt(int level) {
        return switch (level) {
            case 1 -> level1;
            case 2 -> level2;
            default -> throw new IllegalArgumentException("No hint level " + level);
        };
    }

    /** 연 힌트 수(0~2). */
    public int count() {
        return (level1 != null ? 1 : 0) + (level2 != null ? 1 : 0);
    }
}
