package com.codingbattle.api.battle;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 대결 규칙 설정 (application.yml의 app.battle). 확인 간격(tick-interval)은 {@link BattleTicker}의 {@code @Scheduled}가
 * 직접 읽는다.
 *
 * <p>점수는 초 단위로 매기므로 시간과 벌점도 모두 초 단위로 떨어져야 한다(예: 1500ms는 안 된다). 맞지 않는 값이면 api가
 * 뜨지 않는다.
 *
 * @param countdown     둘 다 준비한 뒤 대결이 시작될 때까지 세는 시간. 0이면 바로 시작한다
 * @param duration      대결 시간
 * @param wrongPenalty  맞히기 전에 낸 틀린 제출 하나마다 점수에 더하는 벌점
 * @param hintPenalties 힌트를 열 때 더하는 벌점. [1단계, 2단계] 순서로 꼭 두 개다
 */
@ConfigurationProperties("app.battle")
public record BattleProperties(
        @DefaultValue("5s") Duration countdown,
        @DefaultValue("30m") Duration duration,
        @DefaultValue("5m") Duration wrongPenalty,
        @DefaultValue({"3m", "7m"}) List<Duration> hintPenalties) {

    /** 대결에서 쓰는 힌트 단계 수. DB에도 단계마다 열이 하나씩 있다(battle_participants.hint1_opened_at, hint2_opened_at). */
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

    /** level단계(1부터) 힌트의 벌점(초). */
    public long hintPenaltySeconds(int level) {
        return hintPenalties.get(level - 1).toSeconds();
    }

    private static void requireWholeSeconds(String name, Duration value, boolean positive) {
        if (value.isNegative() || (positive && value.isZero()) || value.toNanosPart() != 0) {
            throw new IllegalArgumentException("app.battle." + name + " must be a whole number of seconds"
                    + (positive ? " above zero" : "") + ", got " + value);
        }
    }
}
