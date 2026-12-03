package com.codingbattle.api.battle;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.api.battle.BattleScoring.Outcome;
import com.codingbattle.api.submission.SubmissionStatus;
import com.codingbattle.common.judge.Verdict;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * 제출을 오래된 것부터 훑어 성적을 매기는 규칙(BattleScoring)을 하나씩 확인한다. Spring도 DB도 없이 제출 목록만 넣는다.
 * 벌점은 실제 설정과 같은 값(틀림 300초, 힌트 180초와 420초, AI 힌트 600초)이다.
 */
class BattleScoringTest {

    private static final Instant STARTS_AT = Instant.parse("2026-12-02T10:00:00Z");

    private final BattleScoring scoring = new BattleScoring(300, List.of(180L, 420L), 600);

    private final List<BattleSubmission> submissions = new ArrayList<>();

    @Test
    void nothingSubmittedIsNotSolvedAndHasNothingPending() {
        assertThat(scoring.evaluate(submissions)).isEqualTo(new Outcome(0, null, null, false));
    }

    @Test
    void wrongAnswersBeforeTheFirstAcceptedOneAreCounted() {
        done(1, 10, Verdict.WA);
        done(2, 20, Verdict.TLE);
        done(3, 30, Verdict.AC);

        assertThat(scoring.evaluate(submissions)).isEqualTo(new Outcome(2, 3L, at(30), false));
    }

    @ParameterizedTest
    @EnumSource(value = Verdict.class, names = {"WA", "TLE", "MLE", "RE"})
    void everyRuntimeFailureCountsAsWrong(Verdict wrong) {
        done(1, 10, wrong);

        assertThat(scoring.evaluate(submissions).wrongCount()).isOne();
    }

    @ParameterizedTest
    @EnumSource(value = Verdict.class, names = {"CE", "SYSTEM_ERROR"})
    void compileErrorsAndSystemErrorsCostNothing(Verdict free) {
        done(1, 10, free);
        done(2, 20, Verdict.AC);

        assertThat(scoring.evaluate(submissions)).isEqualTo(new Outcome(0, 2L, at(20), false));
    }

    @Test
    void submissionsAfterTheCountedAcceptedOneAreIgnored() {
        done(1, 10, Verdict.AC);
        done(2, 20, Verdict.WA);
        done(3, 30, Verdict.AC);

        assertThat(scoring.evaluate(submissions)).isEqualTo(new Outcome(0, 1L, at(10), false));
    }

    @Test
    void anEarlierWrongAnswerJudgedAfterALaterAcceptedOneStillCounts() {
        // 1번(WA)이 아직 채점 중인데 2번(AC)이 먼저 채점됐다. 1번이 정답일 수도 있으니 아직 맞힌 것으로 치지 않는다.
        pending(1, 10);
        done(2, 20, Verdict.AC);
        assertThat(scoring.evaluate(submissions)).isEqualTo(new Outcome(0, null, null, true));

        // 1번이 WA로 나오면, 제출 순서대로 훑어 1번은 틀린 수에 들고 2번이 점수에 들어가는 정답이 된다.
        submissions.set(0, doneSubmission(1, 10, Verdict.WA));
        assertThat(scoring.evaluate(submissions)).isEqualTo(new Outcome(1, 2L, at(20), false));
    }

    @Test
    void anEarlierAcceptedAnswerJudgedLateReplacesTheLaterOne() {
        pending(1, 10);
        done(2, 20, Verdict.AC);

        submissions.set(0, doneSubmission(1, 10, Verdict.AC));

        assertThat(scoring.evaluate(submissions)).isEqualTo(new Outcome(0, 1L, at(10), false));
    }

    @Test
    void wrongAnswersAfterAPendingSubmissionAreNotCountedYet() {
        // 채점 중인 제출에서 멈추므로 그 뒤의 WA는 아직 세지 않는다. 앞의 것이 AC면 영영 세지 않는다.
        done(1, 10, Verdict.WA);
        pending(2, 20);
        done(3, 30, Verdict.WA);

        assertThat(scoring.evaluate(submissions)).isEqualTo(new Outcome(1, null, null, true));
    }

    @Test
    void aSubmissionPendingAfterTheAcceptedOneDoesNotChangeTheOutcomeButIsReported() {
        // 정답 뒤의 제출은 성적에 들지 않지만, 시간이 끝났을 때 모든 제출의 결과를 기다리려면 채점 중인지 알아야 한다.
        done(1, 10, Verdict.AC);
        pending(2, 20);

        assertThat(scoring.evaluate(submissions)).isEqualTo(new Outcome(0, 1L, at(10), true));
    }

    @Test
    void submissionsAreWalkedInSubmissionOrderWhateverOrderTheyArriveIn() {
        // 같은 시각이면 먼저 저장된(id가 작은) 것이 앞이다.
        submissions.add(doneSubmission(7, 20, Verdict.AC));
        submissions.add(doneSubmission(5, 20, Verdict.WA));
        submissions.add(doneSubmission(9, 10, Verdict.RE));

        assertThat(scoring.evaluate(submissions)).isEqualTo(new Outcome(2, 7L, at(20), false));
    }

    @Test
    void scoreIsWholeSecondsSinceTheStartPlusPenalties() {
        // 2분 30.9초에 맞혔다. 초 아래는 버린다. 틀린 제출 2개(600초), 정답 전에 연 1단계 힌트(180초).
        Outcome solved = new Outcome(2, 9L, STARTS_AT.plusMillis(150_900), false);
        HintOpenings hints = new HintOpenings(at(40), null, null);

        assertThat(scoring.score(STARTS_AT, solved, hints)).isEqualTo(150 + 600 + 180);
    }

    @Test
    void hintsOpenedAfterTheAcceptedSubmissionAreNotInTheScore() {
        // 정답을 100초에 제출하고 채점을 기다리는 동안 101초에 2단계 힌트를 열었다. 그 힌트는 점수에 들지 않는다.
        // 정답을 낸 바로 그 시각에 연 힌트는 든다("그 시각이거나 그 전").
        Outcome solved = new Outcome(0, 3L, at(100), false);

        assertThat(scoring.score(STARTS_AT, solved, new HintOpenings(at(100), at(101), null))).isEqualTo(100 + 180);
        assertThat(scoring.score(STARTS_AT, solved, new HintOpenings(at(50), at(100), null))).isEqualTo(100 + 180 + 420);
    }

    @Test
    void bestPossibleScoreIsWhatTheyWouldGetIfTheySolvedItRightNow() {
        // 지금 5분 0.5초. 틀린 제출 1개, 힌트 둘을 모두 열었다.
        HintOpenings hints = new HintOpenings(at(10), at(20), null);

        assertThat(scoring.bestPossibleScore(STARTS_AT, STARTS_AT.plusMillis(300_500), 1, hints))
                .isEqualTo(300 + 300 + 180 + 420);
    }

    /**
     * AI 힌트도 같은 규칙이다. 연 시각은 답을 받아 적은 때라서, 정답을 100초에 내고 105초에 AI 힌트를 받았다면(요청은 90초에
     * 했어도) 점수에 들지 않는다. 정답을 내기 전에 받은 AI 힌트는 600초가 든다.
     */
    @Test
    void theAiHintCountsOnlyIfItArrivedBeforeTheAcceptedSubmission() {
        Outcome solved = new Outcome(0, 3L, at(100), false);

        assertThat(scoring.score(STARTS_AT, solved, new HintOpenings(at(10), at(20), at(105)))).isEqualTo(100 + 180 + 420);
        assertThat(scoring.score(STARTS_AT, solved, new HintOpenings(at(10), at(20), at(100))))
                .isEqualTo(100 + 180 + 420 + 600);
    }

    /** AI 힌트를 받은 사람이 지금 맞혀도 받을 점수에는 AI 힌트의 벌점이 든다. 조기 종료(OPPONENT_CANNOT_WIN)가 이 값을 본다. */
    @Test
    void theAiHintRaisesTheBestPossibleScore() {
        HintOpenings hints = new HintOpenings(at(10), at(20), at(30));

        assertThat(scoring.bestPossibleScore(STARTS_AT, at(40), 0, hints)).isEqualTo(40 + 180 + 420 + 600);
        assertThat(hints.count()).isEqualTo(3);
        assertThat(hints.writtenCount()).isEqualTo(2);
        assertThat(hints.openedAt(HintOpenings.AI_LEVEL)).isEqualTo(at(30));
    }

    @Test
    void elapsedSecondsRoundDown() {
        assertThat(BattleScoring.elapsedSeconds(STARTS_AT, STARTS_AT.plusMillis(1_999))).isOne();
        assertThat(BattleScoring.elapsedSeconds(STARTS_AT, STARTS_AT)).isZero();
    }

    private void done(long id, int secondsAfterStart, Verdict verdict) {
        submissions.add(doneSubmission(id, secondsAfterStart, verdict));
    }

    private void pending(long id, int secondsAfterStart) {
        submissions.add(new BattleSubmission(id, 1, at(secondsAfterStart), SubmissionStatus.JUDGING, null, null, null));
    }

    private static BattleSubmission doneSubmission(long id, int secondsAfterStart, Verdict verdict) {
        return new BattleSubmission(id, 1, at(secondsAfterStart), SubmissionStatus.DONE, verdict, null, null);
    }

    private static Instant at(int secondsAfterStart) {
        return STARTS_AT.plusSeconds(secondsAfterStart);
    }
}
