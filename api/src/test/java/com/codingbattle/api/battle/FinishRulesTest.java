package com.codingbattle.api.battle;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.api.battle.BattleScoring.Outcome;
import com.codingbattle.api.battle.FinishRules.Decision;
import com.codingbattle.api.battle.FinishRules.Finish;
import com.codingbattle.api.battle.FinishRules.Standing;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * 대결을 언제 어떻게 끝내는지(FinishRules)를 두 사람의 성적과 지금 시각만 넣어 확인한다. 1번 사용자를 A, 2번을 B라고 부른다.
 */
class FinishRulesTest {

    private static final Instant STARTS_AT = Instant.parse("2026-12-02T10:00:00Z");
    private static final Instant ENDS_AT = STARTS_AT.plusSeconds(1800);
    private static final Instant MIDWAY = STARTS_AT.plusSeconds(600);

    @Test
    void bothSolvedFinishesAtOnceAndTheLowerScoreWins() {
        Decision decision = decide(BattleStatus.IN_PROGRESS, MIDWAY, solved(1, 100, 400), solved(2, 200, 300));

        assertThat(decision).isEqualTo(new Finish(FinishReason.BOTH_SOLVED, 2L));
    }

    @Test
    void onAScoreTieTheEarlierSolverWinsAndAnExactTieIsADraw() {
        assertThat(decide(BattleStatus.IN_PROGRESS, MIDWAY, solved(1, 120, 500), solved(2, 100, 500)))
                .isEqualTo(new Finish(FinishReason.BOTH_SOLVED, 2L));
        assertThat(decide(BattleStatus.IN_PROGRESS, MIDWAY, solved(1, 100, 500), solved(2, 100, 500)))
                .isEqualTo(new Finish(FinishReason.BOTH_SOLVED, null));
    }

    @Test
    void bothSolvedStaysBothSolvedEvenWhenTheLastResultArrivesAfterTheEnd() {
        // 정답은 시간 안에 냈고 채점만 늦게 끝났다. 정답 뒤에 낸 제출이 아직 채점 중이어도 성적은 바뀌지 않으므로 기다리지 않는다.
        Standing aWithLaterPending = new Standing(1, new Outcome(0, 11L, at(1700), true), 1700L, 0);

        assertThat(decide(BattleStatus.FINISHING, ENDS_AT.plusSeconds(30), aWithLaterPending, solved(2, 1790, 1790)))
                .isEqualTo(new Finish(FinishReason.BOTH_SOLVED, 1L));
    }

    @Test
    void opponentWhoCanNoLongerWinEndsTheBattleEarly() {
        // A는 600초에 맞혔다(점수 600). B가 지금 맞혀도 600초(경과) + 0이라 같거나 크다. 점수가 같아도 먼저 맞힌 A가 이긴다.
        Decision decision = decide(BattleStatus.IN_PROGRESS, MIDWAY, solved(1, 600, 600), unsolved(2, 600, false));

        assertThat(decision).isEqualTo(new Finish(FinishReason.OPPONENT_CANNOT_WIN, 1L));
    }

    @Test
    void opponentWhoCanStillWinKeepsTheBattleGoing() {
        // A는 벌점 때문에 점수가 900이다. B는 지금 맞히면 899라 아직 이길 수 있다.
        Decision decision = decide(BattleStatus.IN_PROGRESS, MIDWAY, solved(1, 300, 900), unsolved(2, 899, false));

        assertThat(decision).isEqualTo(Decision.KEEP_GOING);
    }

    @Test
    void anOpponentWithAPendingSubmissionIsWaitedFor() {
        // B의 채점 중인 제출이 정답이면 B가 이길 수도 있다. 점수로는 이미 질 것 같아도 결과를 기다린다.
        Decision decision = decide(BattleStatus.IN_PROGRESS, MIDWAY, solved(1, 100, 100), unsolved(2, 5000, true));

        assertThat(decision).isEqualTo(Decision.KEEP_GOING);
    }

    @Test
    void nobodySolvedBeforeTheEndKeepsGoing() {
        assertThat(decide(BattleStatus.IN_PROGRESS, MIDWAY, unsolved(1, 600, false), unsolved(2, 600, false)))
                .isEqualTo(Decision.KEEP_GOING);
    }

    @Test
    void timeUpWithAPendingSubmissionWaitsForItsResult() {
        Decision decision = decide(BattleStatus.IN_PROGRESS, ENDS_AT, unsolved(1, 1800, true), unsolved(2, 1800, false));

        assertThat(decision).isEqualTo(Decision.WAIT_FOR_JUDGING);
    }

    @Test
    void timeUpWithNothingPendingFinishesForTheOnlySolverOrAsADraw() {
        // 시간이 끝난 뒤에는 OPPONENT_CANNOT_WIN 대신 TIME_UP이다. 끝난 이유는 시간이다.
        assertThat(decide(BattleStatus.IN_PROGRESS, ENDS_AT, unsolved(1, 1800, false), solved(2, 1500, 2700)))
                .isEqualTo(new Finish(FinishReason.TIME_UP, 2L));
        assertThat(decide(BattleStatus.FINISHING, ENDS_AT.plusSeconds(5), unsolved(1, 1805, false), unsolved(2, 1805, false)))
                .isEqualTo(new Finish(FinishReason.TIME_UP, null));
    }

    @Test
    void aFinishingBattleCountsAsTimeUpEvenIfTheClockSaysOtherwise() {
        // FINISHING은 이미 시간이 끝났다고 정한 상태다. 시계가 어떻든 다시 진행 중으로 돌아가지 않는다.
        assertThat(decide(BattleStatus.FINISHING, MIDWAY, unsolved(1, 600, false), unsolved(2, 600, false)))
                .isEqualTo(new Finish(FinishReason.TIME_UP, null));
    }

    private static Decision decide(BattleStatus status, Instant now, Standing first, Standing second) {
        return FinishRules.decide(status, ENDS_AT, now, first, second);
    }

    /** 시작 뒤 solvedSecond초에 맞혔고 점수가 score인 사람. 채점 중인 제출은 없다. */
    private static Standing solved(long userId, int solvedSecond, long score) {
        return new Standing(userId, new Outcome(0, userId * 10, at(solvedSecond), false), score, 0);
    }

    /** 아직 못 맞혔고, 지금 맞히면 bestPossibleScore를 받는 사람. */
    private static Standing unsolved(long userId, long bestPossibleScore, boolean pending) {
        return new Standing(userId, new Outcome(0, null, null, pending), null, bestPossibleScore);
    }

    private static Instant at(int secondsAfterStart) {
        return STARTS_AT.plusSeconds(secondsAfterStart);
    }
}
