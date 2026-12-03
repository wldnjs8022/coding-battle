package com.codingbattle.api.battle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import com.codingbattle.api.battle.SerialOracle.Forfeit;
import com.codingbattle.api.battle.SerialOracle.Judge;
import com.codingbattle.api.battle.SerialOracle.Outcome;
import com.codingbattle.api.battle.SerialOracle.SubmissionState;
import com.codingbattle.api.battle.SerialOracle.Submit;
import com.codingbattle.api.submission.SubmissionStatus;
import com.codingbattle.common.judge.Verdict;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 동시성 테스트의 정답지({@link SerialOracle})가 모으는 끝 상태를 손으로 셀 수 있는 경우로 확인한다. 정답지가 너무 너그러우면
 * 동시성 테스트가 틀린 끝을 놓치고, 너무 좁으면 맞는 끝을 틀렸다고 한다.
 */
class SerialOracleTest {

    private static final long HOST = 1;
    private static final long GUEST = 2;
    private static final Instant STARTS_AT = Instant.parse("2026-12-03T10:00:00Z");
    private static final Instant ENDS_AT = STARTS_AT.plusSeconds(1800);

    private final BattleScoring scoring = new BattleScoring(300, List.of(180L, 420L), 600);

    @Test
    void bothCorrectAnswersAlwaysEndAsBothSolvedWithTheLowerScoreWinning() {
        SerialOracle oracle = oracle(STARTS_AT.plusSeconds(20));

        Set<Outcome> outcomes = oracle.outcomes(BattleStatus.IN_PROGRESS,
                List.of(pending(11, HOST, 10), pending(12, GUEST, 12)),
                List.of(new Judge(11, Verdict.AC), new Judge(12, Verdict.AC)));

        assertThat(outcomes).singleElement().satisfies(outcome -> {
            assertThat(outcome.reason()).isEqualTo(FinishReason.BOTH_SOLVED);
            assertThat(outcome.winnerUserId()).isEqualTo(HOST);
            assertThat(outcome.participants()).extracting(SerialOracle.Standing::scoreSeconds).containsExactly(10, 12);
        });
    }

    /** 기권 둘과 정답 결과 둘이 섞이면, 먼저 된 기권 쪽의 상대가 이기거나 둘 다 맞힘으로 끝난다. 그 밖의 끝은 없다. */
    @Test
    void forfeitsAndResultsTogetherEndInOneOfTheirSerialOutcomes() {
        SerialOracle oracle = oracle(STARTS_AT.plusSeconds(20));

        Set<Outcome> outcomes = oracle.outcomes(BattleStatus.IN_PROGRESS,
                List.of(pending(11, HOST, 10), pending(12, GUEST, 12)),
                List.of(new Judge(11, Verdict.AC), new Judge(12, Verdict.AC), new Forfeit(HOST), new Forfeit(GUEST)));

        assertThat(outcomes).extracting(Outcome::reason, Outcome::winnerUserId, Outcome::forfeitedBy)
                .containsOnly(
                        tuple(FinishReason.FORFEIT, GUEST, HOST),
                        tuple(FinishReason.FORFEIT, HOST, GUEST),
                        tuple(FinishReason.BOTH_SOLVED, HOST, null));
        // 기권으로 끝났어도 그때까지 반영된 정답은 성적에 남는다. 방장의 기권 앞에 반영된 정답이 없거나, 방장 것만 있거나,
        // 상대 것만 있는 순서가 있다. 둘 다 반영됐다면 그때 이미 둘 다 맞힘으로 끝나 기권은 거절된다.
        assertThat(outcomes)
                .filteredOn(outcome -> outcome.reason() == FinishReason.FORFEIT && Long.valueOf(HOST).equals(outcome.forfeitedBy()))
                .extracting(outcome -> outcome.participants().get(0).solved(), outcome -> outcome.participants().get(1).solved())
                .containsExactlyInAnyOrder(tuple(false, false), tuple(true, false), tuple(false, true));
    }

    /** 결과를 기다리는 대결은 채점 중인 제출이 하나라도 남으면 끝나지 않는다. */
    @Test
    void aFinishingBattleWaitsForEveryPendingResult() {
        SerialOracle oracle = oracle(ENDS_AT);

        Set<Outcome> outcomes = oracle.outcomes(BattleStatus.FINISHING,
                List.of(pending(11, HOST, 1700), pending(12, GUEST, 1750)),
                List.of(new Judge(11, Verdict.AC)));

        assertThat(outcomes).singleElement().satisfies(outcome -> {
            assertThat(outcome.status()).isEqualTo(BattleStatus.FINISHING);
            assertThat(outcome.reason()).isNull();
        });
    }

    /**
     * 종료 시각 1ms 전의 제출과 종료 시각의 확인. 제출이 먼저면 받아지고 FINISHING으로 기다린다. 확인이 먼저면 시간 종료로 끝나고
     * 제출은 거절돼 남지 않는다. "제출이 남아 있는데 시간 종료"인 끝은 어느 순서로도 나오지 않는다.
     */
    @Test
    void aSubmissionAtTheLastMomentIsEitherAcceptedAndWaitedForOrRefused() {
        SerialOracle oracle = oracle(ENDS_AT);

        Set<Outcome> outcomes = oracle.outcomes(BattleStatus.IN_PROGRESS, List.of(),
                List.of(new Submit(21, HOST, ENDS_AT.minusMillis(1))));

        assertThat(outcomes).extracting(Outcome::status, Outcome::reason, Outcome::submissions)
                .containsOnly(
                        tuple(BattleStatus.FINISHING, null,
                                List.of(new SubmissionState(21, HOST, false, null))),
                        tuple(BattleStatus.FINISHED, FinishReason.TIME_UP, List.of()));
    }

    /**
     * 한 사람의 결과 둘(10초 WA, 20초 AC) 사이에 상대의 기권이 끼는 순서도 직렬 순서다. 그 끝(방장의 기권승, 방장의 정답은 성적에
     * 없다)을 정답지는 받아들인다. 정답지는 일의 순서만 보고 일이 실제로 일어난 때는 보지 않기 때문이다. 두 결과가 다 커밋된
     * 뒤에 시작한 기권이 이 끝을 냈다면 틀린 것인데, 그것은 일이 일어나는 때를 래치로 정한 BattleFinishRaceTest가 가려낸다.
     */
    @Test
    void aForfeitBetweenTwoResultsOfOnePlayerIsASerialOrder() {
        SerialOracle oracle = oracle(STARTS_AT.plusSeconds(30));

        // 상대는 5초에 맞혔다. 방장의 10초 제출과 20초 제출이 채점 중이다.
        Set<Outcome> outcomes = oracle.outcomes(BattleStatus.IN_PROGRESS,
                List.of(done(10, GUEST, 5, Verdict.AC), pending(11, HOST, 10), pending(12, HOST, 20)),
                List.of(new Judge(11, Verdict.WA), new Judge(12, Verdict.AC), new Forfeit(GUEST)));

        assertThat(outcomes)
                .extracting(Outcome::reason, Outcome::winnerUserId, outcome -> outcome.participants().get(0).solved())
                .contains(
                        tuple(FinishReason.BOTH_SOLVED, GUEST, true),
                        tuple(FinishReason.FORFEIT, HOST, false));
    }

    private SerialOracle oracle(Instant now) {
        return new SerialOracle(scoring, STARTS_AT, ENDS_AT, now, HOST, GUEST);
    }

    private static BattleSubmission done(long id, long userId, int secondsAfterStart, Verdict verdict) {
        return new BattleSubmission(id, userId, STARTS_AT.plusSeconds(secondsAfterStart), SubmissionStatus.DONE, verdict,
                null, null);
    }

    private static BattleSubmission pending(long id, long userId, int secondsAfterStart) {
        return new BattleSubmission(id, userId, STARTS_AT.plusSeconds(secondsAfterStart), SubmissionStatus.PENDING,
                null, null, null);
    }
}
