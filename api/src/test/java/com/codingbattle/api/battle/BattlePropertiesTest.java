package com.codingbattle.api.battle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** 대결 설정(app.battle.*)의 검사. 맞지 않는 값이면 api가 뜨지 않는다. */
class BattlePropertiesTest {

    private static final List<Duration> HINT_PENALTIES = List.of(Duration.ofMinutes(3), Duration.ofMinutes(7));
    private static final Duration AI_HINT_PENALTY = Duration.ofMinutes(10);

    @Test
    void defaultsAreTheDesignDocumentsRules() {
        BattleProperties properties = new BattleProperties(
                Duration.ofSeconds(5), Duration.ofMinutes(30), Duration.ofMinutes(5),
                HINT_PENALTIES, AI_HINT_PENALTY, FinishStrategy.PESSIMISTIC, 5);

        assertThat(properties.countdownSeconds()).isEqualTo(5);
        assertThat(properties.durationSeconds()).isEqualTo(1800);
        assertThat(properties.wrongPenaltySeconds()).isEqualTo(300);
        assertThat(properties.hintPenaltySeconds()).containsExactly(180L, 420L);
        assertThat(properties.hintPenaltySeconds(2)).isEqualTo(420);
        assertThat(properties.aiHintPenaltySeconds()).isEqualTo(600);
    }

    /**
     * 아무것도 적지 않았을 때의 값. 끝내기 방법의 기본값은 3단계의 비관적 락이다. application.yml이 값을 지워도 같은 방법으로
     * 뜨도록 코드의 기본값도 같아야 한다. AI 힌트의 벌점은 10분이다.
     */
    @Test
    void withNothingConfiguredTheBattleUsesTheDefaults() {
        BattleProperties properties = bind(Map.of());

        assertThat(properties.countdown()).isEqualTo(Duration.ofSeconds(5));
        assertThat(properties.duration()).isEqualTo(Duration.ofMinutes(30));
        assertThat(properties.finishStrategy()).isEqualTo(FinishStrategy.PESSIMISTIC);
        assertThat(properties.optimisticMaxAttempts()).isEqualTo(5);
        assertThat(properties.aiHintPenalty()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void theFinishStrategyIsChosenByName() {
        BattleProperties properties = bind(Map.of(
                "app.battle.finish-strategy", "OPTIMISTIC", "app.battle.optimistic-max-attempts", "3"));

        assertThat(properties.finishStrategy()).isEqualTo(FinishStrategy.OPTIMISTIC);
        assertThat(properties.optimisticMaxAttempts()).isEqualTo(3);
        // 테스트에만 있는 순진한 방법은 설정으로 고를 수 없다.
        assertThatThrownBy(() -> bind(Map.of("app.battle.finish-strategy", "NAIVE_CONDITIONAL")))
                .isInstanceOf(BindException.class);
    }

    @Test
    void thereMustBeExactlyTwoHintPenalties() {
        assertThatThrownBy(() -> new BattleProperties(
                Duration.ofSeconds(5), Duration.ofMinutes(30), Duration.ofMinutes(5), List.of(Duration.ofMinutes(3)),
                AI_HINT_PENALTY, FinishStrategy.PESSIMISTIC, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("hint-penalties");
    }

    @Test
    void timesMustBeWholeSecondsBecauseScoresAre() {
        assertThatThrownBy(() -> new BattleProperties(
                Duration.ofSeconds(5), Duration.ofMinutes(30), Duration.ofMillis(1500),
                HINT_PENALTIES, AI_HINT_PENALTY, FinishStrategy.PESSIMISTIC, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("wrong-penalty");
        assertThatThrownBy(() -> new BattleProperties(
                Duration.ofSeconds(5), Duration.ZERO, Duration.ofMinutes(5),
                HINT_PENALTIES, AI_HINT_PENALTY, FinishStrategy.PESSIMISTIC, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("duration");
    }

    /** AI 힌트의 벌점은 다른 벌점처럼 초 단위로 떨어져야 하고, 0보다 커야 한다(공짜 AI 힌트는 없다). */
    @Test
    void theAiHintPenaltyIsWholeSecondsAboveZero() {
        assertThat(bind(Map.of("app.battle.ai-hint-penalty", "90s")).aiHintPenaltySeconds()).isEqualTo(90);
        for (Duration wrong : List.of(Duration.ZERO, Duration.ofSeconds(-60), Duration.ofMillis(60_500))) {
            assertThatThrownBy(() -> new BattleProperties(
                    Duration.ofSeconds(5), Duration.ofMinutes(30), Duration.ofMinutes(5),
                    HINT_PENALTIES, wrong, FinishStrategy.PESSIMISTIC, 5))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("ai-hint-penalty");
        }
    }

    @Test
    void theOptimisticStrategyNeedsAtLeastOneAttempt() {
        assertThatThrownBy(() -> new BattleProperties(
                Duration.ofSeconds(5), Duration.ofMinutes(30), Duration.ofMinutes(5),
                HINT_PENALTIES, AI_HINT_PENALTY, FinishStrategy.OPTIMISTIC, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("optimistic-max-attempts");
    }

    /** Spring Boot가 application.yml을 읽을 때와 같은 방법(생성자 바인딩, @DefaultValue)으로 만든다. */
    private static BattleProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values)).bindOrCreate("app.battle", BattleProperties.class);
    }
}
