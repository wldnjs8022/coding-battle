package com.codingbattle.api.battle;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 대결 규칙과 끝내기 방법 설정 (application.yml의 app.battle). 확인 간격(tick-interval)은 {@link BattleTicker}의
 * {@code @Scheduled}가 직접 읽는다.
 *
 * <p>점수는 초 단위로 매기므로 시간과 벌점도 모두 초 단위로 떨어져야 한다(예: 1500ms는 안 된다). 맞지 않는 값이면 api가
 * 뜨지 않는다.
 *
 * @param countdown             둘 다 준비한 뒤 대결이 시작될 때까지 세는 시간. 0이면 바로 시작한다
 * @param duration              대결 시간
 * @param wrongPenalty          맞히기 전에 낸 틀린 제출 하나마다 점수에 더하는 벌점
 * @param hintPenalties         글 힌트를 열 때 더하는 벌점. [1단계, 2단계] 순서로 꼭 두 개다
 * @param aiHintPenalty         5단계의 AI 힌트를 받을 때 더하는 벌점. 0보다 커야 한다. AI 힌트는 글 힌트를 다 연 뒤에 받는
 *                              마지막 수단이라 공짜일 수 없다
 * @param finishStrategy        대결을 끝내는 임계 구역을 지키는 방법({@link FinishStrategy}). 기본값은 3단계의 비관적 락이다
 * @param optimisticMaxAttempts 낙관적 락이 한 번 확인할 때 쓰기를 시도하는 최대 횟수. 1 이상이다. 충돌하면 쉬지 않고 바로
 *                              다시 읽고 다시 정한다. 다 쓰면 예외 없이 그만두고 다음 확인(1초마다 도는 스케줄러)에 맡긴다.
 *                              기권이 다 쓰면 409(BATTLE_BUSY)다({@link OptimisticFinisher})
 */
@ConfigurationProperties("app.battle")
public record BattleProperties(
        @DefaultValue("5s") Duration countdown,
        @DefaultValue("30m") Duration duration,
        @DefaultValue("5m") Duration wrongPenalty,
        @DefaultValue({"3m", "7m"}) List<Duration> hintPenalties,
        @DefaultValue("10m") Duration aiHintPenalty,
        @DefaultValue("PESSIMISTIC") FinishStrategy finishStrategy,
        @DefaultValue("5") int optimisticMaxAttempts) {

    /**
     * 대결에서 쓰는 글 힌트 단계 수. DB에도 단계마다 열이 하나씩 있다(battle_participants.hint1_opened_at, hint2_opened_at).
     * AI 힌트는 그다음 단계({@link HintOpenings#AI_LEVEL})이고 열이 따로 있다(ai_hint_opened_at).
     */
    public static final int HINT_LEVELS = 2;

    public BattleProperties {
        requireWholeSeconds("countdown", countdown, false);
        requireWholeSeconds("duration", duration, true);
        requireWholeSeconds("wrong-penalty", wrongPenalty, false);
        if (hintPenalties.size() != HINT_LEVELS) {
            throw new IllegalArgumentException(
                    "app.battle.hint-penalties needs exactly " + HINT_LEVELS + " values, got " + hintPenalties);
        }
        for (Duration penalty : hintPenalties) {
            requireWholeSeconds("hint-penalties", penalty, false);
        }
        hintPenalties = List.copyOf(hintPenalties);
        requireWholeSeconds("ai-hint-penalty", aiHintPenalty, true);
        if (optimisticMaxAttempts < 1) {
            throw new IllegalArgumentException(
                    "app.battle.optimistic-max-attempts must be at least 1, got " + optimisticMaxAttempts);
        }
    }

    public long countdownSeconds() {
        return countdown.toSeconds();
    }

    public long durationSeconds() {
        return duration.toSeconds();
    }

    public long wrongPenaltySeconds() {
        return wrongPenalty.toSeconds();
    }

    /** 힌트 단계마다의 벌점(초). [1단계, 2단계] */
    public List<Long> hintPenaltySeconds() {
        return hintPenalties.stream().map(Duration::toSeconds).toList();
    }

    /** level단계(1부터) 글 힌트의 벌점(초). */
    public long hintPenaltySeconds(int level) {
        return hintPenalties.get(level - 1).toSeconds();
    }

    /** AI 힌트의 벌점(초). */
    public long aiHintPenaltySeconds() {
        return aiHintPenalty.toSeconds();
    }

    private static void requireWholeSeconds(String name, Duration value, boolean positive) {
        if (value == null || value.isNegative() || (positive && value.isZero()) || value.toNanosPart() != 0) {
            throw new IllegalArgumentException("app.battle." + name + " must be a whole number of seconds"
                    + (positive ? " above zero" : "") + ", got " + value);
        }
    }
}
