package com.codingbattle.api.battle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 대결 설정(app.battle.*)의 검사. 맞지 않는 값이면 api가 뜨지 않는다. */
class BattlePropertiesTest {

    @Test
    void defaultsAreTheDesignDocumentsRules() {
        BattleProperties properties = new BattleProperties(
                Duration.ofSeconds(5), Duration.ofMinutes(30), Duration.ofMinutes(5),
                List.of(Duration.ofMinutes(3), Duration.ofMinutes(7)));

        assertThat(properties.countdownSeconds()).isEqualTo(5);
        assertThat(properties.durationSeconds()).isEqualTo(1800);
        assertThat(properties.wrongPenaltySeconds()).isEqualTo(300);
        assertThat(properties.hintPenaltySeconds()).containsExactly(180L, 420L);
        assertThat(properties.hintPenaltySeconds(2)).isEqualTo(420);
    }

    @Test
    void thereMustBeExactlyTwoHintPenalties() {
        assertThatThrownBy(() -> new BattleProperties(
                Duration.ofSeconds(5), Duration.ofMinutes(30), Duration.ofMinutes(5), List.of(Duration.ofMinutes(3))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("hint-penalties");
    }

    @Test
    void timesMustBeWholeSecondsBecauseScoresAre() {
        assertThatThrownBy(() -> new BattleProperties(
                Duration.ofSeconds(5), Duration.ofMinutes(30), Duration.ofMillis(1500),
                List.of(Duration.ofMinutes(3), Duration.ofMinutes(7))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("wrong-penalty");
        assertThatThrownBy(() -> new BattleProperties(
                Duration.ofSeconds(5), Duration.ZERO, Duration.ofMinutes(5),
                List.of(Duration.ofMinutes(3), Duration.ofMinutes(7))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("duration");
    }
}
