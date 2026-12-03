package com.codingbattle.api.battle;

import static com.codingbattle.api.battle.FinishRace.FORFEITED_BY;
import static com.codingbattle.api.battle.FinishRace.REFUSED;
import static com.codingbattle.api.battle.FinishRace.ROUND_TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.codingbattle.api.BattleMessages;
import com.codingbattle.api.FakeWorker;
import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.TestClock;
import com.codingbattle.api.battle.BattleClient.Player;
import com.codingbattle.api.battle.FinishRace.Counters;
import com.codingbattle.api.battle.FinishRace.Expected;
import com.codingbattle.api.battle.FinishRace.FinishedBy;
import com.codingbattle.api.battle.FinishRace.HeldTransaction;
import com.codingbattle.api.battle.FinishRace.Kind;
import com.codingbattle.api.battle.FinishRace.LastMoment;
import com.codingbattle.api.battle.FinishRace.Observation;
import com.codingbattle.api.battle.FinishRace.Prepared;
import com.codingbattle.api.battle.FinishRace.Race;
import com.codingbattle.api.battle.FinishRace.Request;
import com.codingbattle.api.battle.FinishRace.Round;
import com.codingbattle.api.battle.FinishRace.Scenario;
import com.codingbattle.api.battle.FinishRace.Timed;
import com.codingbattle.api.battle.FinishRace.Variant;
import com.codingbattle.api.battle.FinishRace.Violation;
import com.codingbattle.api.battle.SerialOracle.Forfeit;
import com.codingbattle.api.battle.SerialOracle.Judge;
import com.codingbattle.api.battle.SerialOracle.Outcome;
import com.codingbattle.api.battle.SerialOracle.Submit;
import com.codingbattle.api.submission.SubmissionStatus;
import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import com.codingbattle.common.judge.Verdict;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 4단계의 완성 조건. 같은 대결을 여러 곳이 한꺼번에 끝내려 해도 종료 소식은 한 번, 승자는 하나이고, 끝 상태는 같은 일을 한
 * 줄로 세워 하나씩 한 결과 중 하나와 같은지 본다. 끝내기 방법 셋(app.battle.finish-strategy) 모두를 상황 여섯(S1~S6)에서 본다.
 * 판을 차리고 요청을 한꺼번에 놓고 끝 상태를 살피는 일은 {@link FinishRace}가 한다(상황마다의 설명도 거기 있다). 같은 판을
 * 여러 번 돌려 방법을 견주는 동시성 실험(ConcurrencyLab)도 그것을 쓴다.
 *
 * <p>판마다 확인하는 것({@link FinishRace.Violation}이 하나도 없어야 한다):
 * <ul>
 *   <li>요청은 모두 예외 없이 끝난다. 기권은 많아야 하나만 받아들여지고 나머지는 BATTLE_OVER다.</li>
 *   <li>종료 소식(BATTLE_FINISHED)은 정확히 한 번이다. S5는 결과가 오기 전에는 0번, 온 뒤에 한 번이다.</li>
 *   <li>DB의 승자와 이유, 두 사람의 성적이 종료 소식과 같다.</li>
 *   <li>DB의 끝 상태(상태, 이유, 승자, 받아들여진 기권, 대결의 제출과 판정, 두 사람의 성적)가 {@link SerialOracle}이 모은
 *       직렬 순서의 결과 중 하나와 같다. 채점 중인 제출을 두고 끝내는 순서는 정답지에 없으므로 너무 이른 종료도 여기서
 *       걸린다. 따로 "시간 안에 받은 제출이 채점 중인데 시간 종료로 끝났는지"도 본다.</li>
 *   <li>끝이 상황을 차린 쪽이 바란 것(예: S1은 BOTH_SOLVED와 점수 규칙의 승자)과 같다.</li>
 *   <li>끝낼 때를 만든 채점 결과나 기권이 끝낸다. 확인(판 안이든 판 뒤든)이 끝냈다면 결과가 끝낼 때를 놓친 것이다.</li>
 * </ul>
 *
 * <p>그리고 래치로 한 가지 순서로만 일어나게 만든 판으로, 테스트에만 있는 순진한 방법은 매번 틀리고 세 방법은 매번 맞는 것을
 * 보인다. 마감 직전 제출(확인 단계가 없는 조건부 UPDATE, version을 올리지 않는 제출), 한 사람의 결과 둘이 겹친 뒤의 기권,
 * FINISHING에서 겹친 마지막 결과 둘과 첫 잡기를 놓친 결과(결과가 행을 잡지 않는 조건부 UPDATE)이다. 시계가 늦은 다른 서버의
 * 조건부 UPDATE, 낙관적 락이 시도를 다 썼을 때 예외 없이 그만두는 것과 그 틈의 기권, 따라잡을 수 없음이 시간이 흘러 막 맞은 틈의
 * 기권, 조건부 UPDATE의 잡기가 0행일 때 다시 읽는 것도 같은 방법으로 본다.
 */
@IntegrationTest
class BattleFinishRaceTest {

    private static final Logger log = LoggerFactory.getLogger(BattleFinishRaceTest.class);

    private static final int ROUNDS = 3;
    /** 래치로 한 가지 순서만 만든 테스트를 되풀이하는 횟수. 순진한 방법이 매번 틀리는지 본다. */
    private static final int RUNS = 3;

    @Autowired
    ApplicationContext context;

    @Autowired
    TestClock clock;

    @Autowired
    BattleMessages messages;

    @Autowired
    BattleService battleService;

    @Autowired
    BattleReferee referee;

    @Autowired
    BattleRepository repository;

    @Autowired
    BattleFinishers finishers;

    @Autowired
    BattleNotifier notifier;

    @Autowired
    BattleClock battleClock;

    @Autowired
    BattleProperties properties;

    @Autowired
    FinishStats stats;

    @Autowired
    JdbcClient jdbcClient;

    private FinishRace race;

    @BeforeEach
    void setUp() {
        race = new FinishRace(context);
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        race.close();
    }

    static Stream<Arguments> strategiesAndScenarios() {
        return Arrays.stream(FinishStrategy.values())
                .flatMap(strategy -> Arrays.stream(Scenario.values()).map(scenario -> Arguments.of(strategy, scenario)));
    }

    /**
     * 판을 {@value #ROUNDS}번 돌린다. 판 번호마다 상황의 경우가 다르다(S1은 점수가 낮은 쪽, 점수가 같으면 먼저 맞힌 쪽, 무승부).
     * S5는 받은 제출의 결과가 오기 전(FINISHING이어야 한다)과 온 뒤(그 결과를 반영한 쪽이 끝내야 한다)를 따로 본다.
     */
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("strategiesAndScenarios")
    void aHundredRequestsAtOnceFinishTheBattleOnceAsSomeSerialOrderWould(FinishStrategy strategy, Scenario scenario)
            throws Exception {
        race.use(Variant.of(strategy));
        for (int round = 0; round < ROUNDS; round++) {
            if (scenario != Scenario.S5_SUBMIT_AT_THE_LAST_MOMENT) {
                Observation observation = race.run(race.prepare(scenario, round), round);
                verify(observation);
                // 시계가 판 동안 멈춰 있으니 끝낼 때는 결과나 기권이 만들고, 그 요청이 끝낸다. 확인이 끝냈다면 그 결과가 끝낼 때를
                // 놓친 것이다. 채점 결과가 바꿀 것이 없어 보여도 대결 행을 쥐는 까닭이다(BattleFinisher#reviewResult).
                assertThat(observation.race().finishedBy()).as("%s: who finished the battle", observation.label())
                        .isIn(FinishedBy.RESULT, FinishedBy.FORFEIT);
                continue;
            }
            LastMoment lastMoment = race.raceAtTheLastMoment(round);
            verify(lastMoment.waiting());
            assertThat(lastMoment.waiting().actual().submissions())
                    .anySatisfy(state -> assertThat(state.id()).isEqualTo(lastMoment.submissionId()));
            // 결과가 오면(FakeWorker가 AC를 보낸다) 그 결과를 반영하는 쪽이 끝낸다. 스케줄러는 멈춰 있다.
            Observation judged = race.finishAfterTheLastMoment(lastMoment);
            assertThat(judged).as("%s: the battle waits for the result", lastMoment.waiting().label()).isNotNull();
            verify(judged);
            assertThat(judged.race().finishedBy())
                    .as("%s: the transaction that applied the result finished the battle", judged.label())
                    .isEqualTo(FinishedBy.RESULT);
        }
    }

    /** 판의 끝을 로그에 남기고, 틀린 것이 하나도 없는지 본다. */
    private void verify(Observation observation) {
        Outcome outcome = observation.actual();
        if (observation.race().requests().isEmpty()) {
            log.info("{}: {} {} winner {}, finished by {}", observation.label(), outcome.status(), outcome.reason(),
                    outcome.winnerUserId(), observation.race().finishedBy());
        } else {
            log.info("{}: {} {} winner {} forfeitedBy {} finished by {} in {} ms, row lock waits {} ({} ms), {}",
                    observation.label(), outcome.status(), outcome.reason(), outcome.winnerUserId(),
                    outcome.forfeitedBy(), observation.race().finishedBy(), observation.race().wallNanos() / 1_000_000,
                    observation.race().spent().rowLockWaits(), observation.race().spent().rowLockTimeMillis(),
                    observation.race().spent().stats());
        }
        assertThat(observation.violations())
                .as("%s (%s): what went wrong", observation.label(), finishers.current().name())
                .isEmpty();
    }

    /**
     * S5를 래치로 한 가지 순서로만 일어나게 한다. 종료 시각 1ms 전에 받은 제출의 트랜잭션을 열어 두고, 종료 시각에 확인 하나가
     * 그 제출을 못 본 채 읽고 정한 뒤 대결 행을 기다리기 시작하면 제출을 커밋한다. 세 방법은 매번 FINISHING으로 결과를 기다리고,
     * 순진한 두 방법(확인 단계가 없는 조건부 UPDATE, version을 올리지 않는 제출)은 매번 그 제출을 무시한 TIME_UP으로 끝낸다.
     * 정답지(SerialOracle)도 그 끝을 어떤 순서로도 나오지 않는 것으로 가려낸다. NAIVE_RESULT는 채점 결과의 길만 다르므로 뺀다.
     */
    @ParameterizedTest
    @EnumSource(value = Variant.class, mode = EnumSource.Mode.EXCLUDE, names = "NAIVE_RESULT")
    void aSubmissionAcceptedOneMillisecondBeforeTheEndIsNeverIgnored(Variant variant) throws Exception {
        race.use(variant);
        for (int run = 0; run < RUNS; run++) {
            FinishStats.Snapshot statsBefore = stats.snapshot();
            Round r = race.newRound();
            List<BattleSubmission> before = repository.findSubmissions(r.battleId());
            Instant lastMoment = r.endsAt().minusMillis(1);
            clock.advanceTo(lastMoment);
            String code = FakeWorker.uniqueCode("one-ms-left");
            CountDownLatch judging = race.holdJudging(code);
            HeldTransaction submit = race.openSubmit(r.host(), r.battleId(), code, variant.submitBumpsVersion());
            clock.advanceTo(r.endsAt());

            Future<?> check = race.inBackground(() -> {
                referee.checkInNewTransaction(r.battleId());
                return null;
            });
            race.awaitWaitingForTheBattleRow(r.battleId(), submit.connectionId());
            submit.commit();
            submit.await();
            check.get(ROUND_TIMEOUT.toSeconds(), TimeUnit.SECONDS);

            Battle battle = repository.find(r.battleId()).orElseThrow();
            Outcome actual = SerialOracle.actual(battle, null, repository.findSubmissions(r.battleId()),
                    repository.findParticipants(r.battleId()));
            Set<Outcome> serial = race.oracle(r, r.endsAt()).outcomes(BattleStatus.IN_PROGRESS, before,
                    List.of(new Submit(submit.submissionId(), r.host().id(), lastMoment)));
            // 받은 제출은 아직 채점 중이다(FakeWorker가 붙잡고 있다).
            assertThat(actual.submissions()).contains(
                    new SerialOracle.SubmissionState(submit.submissionId(), r.host().id(), false, null));
            if (variant.naive()) {
                // 틀린다: 시간 안에 받은 제출을 무시하고 시간 종료로 끝냈다. 어떤 직렬 순서로도 나오지 않는 끝이다.
                assertThat(battle.status()).isEqualTo(BattleStatus.FINISHED);
                assertThat(battle.finishReason()).isEqualTo(FinishReason.TIME_UP);
                assertThat(messages.toBattle(r.battleId(), "BATTLE_FINISHED")).hasSize(1);
                assertThat(serial).doesNotContain(actual);
            } else {
                assertThat(battle.status()).isEqualTo(BattleStatus.FINISHING);
                assertThat(messages.toBattle(r.battleId(), "BATTLE_FINISHED")).isEmpty();
                assertThat(serial).contains(actual);
                // 센 값은 api 전체의 것이라 다른 테스트가 남긴 채점 결과가 다른 대결에서 더할 수 있다. 그래서 이 대결이 반드시
                // 더한 만큼만 본다.
                FinishStats.Snapshot counted = stats.snapshot().minus(statsBefore);
                switch (variant) {
                    // 끝내기로 잡았다가 확인하고 FINISHING으로 고쳤다.
                    case CONDITIONAL -> assertThat(counted.conditionalCorrections()).isPositive();
                    // 제출이 올린 version 때문에 첫 쓰기가 0행이었고, 다시 읽어 FINISHING으로 바꿨다.
                    case OPTIMISTIC -> assertThat(counted.optimisticConflicts()).isPositive();
                    default -> {
                        // 비관적 락은 잠근 뒤에 읽으므로 고칠 것도 부딪힐 것도 없다(세는 값이 없다).
                    }
                }
            }

            // 결과가 오게 한다. 세 방법은 그 결과로 끝내고(시간 안의 정답이라 방장이 이긴다), 순진한 방법은 이미 끝났다.
            judging.countDown();
            await().atMost(BattleClient.TIMEOUT).until(() -> repository.findSubmissions(r.battleId()).stream()
                    .allMatch(submission -> submission.status() == SubmissionStatus.DONE));
            if (!variant.naive()) {
                await().atMost(BattleClient.TIMEOUT)
                        .until(() -> messages.toBattle(r.battleId(), "BATTLE_FINISHED").size() == 1);
                assertThat(repository.find(r.battleId()).orElseThrow())
                        .extracting(Battle::status, Battle::finishReason, Battle::winnerUserId)
                        .containsExactly(BattleStatus.FINISHED, FinishReason.TIME_UP, r.host().id());
            }
        }
    }

    /** 한 사람의 결과 둘 중 앞의 것(10초에 낸 제출)의 결과. */
    enum FirstResult {
        /** 워커가 보낸 WA. 틀린 수가 1이 되어 성적이 바뀐다. */
        WRONG_ANSWER(Verdict.WA, 1, 320),
        /** 채점 요청이 DLQ로 가서 SYSTEM_ERROR로 끝났다(JudgeResultService#giveUp). 벌점이 없어 성적이 바뀌지 않는다. */
        GIVEN_UP(Verdict.SYSTEM_ERROR, 0, 20);

        final Verdict verdict;
        /** 두 결과가 다 반영된 뒤 방장의 틀린 수. */
        final int hostWrongCount;
        /** 두 결과가 다 반영된 뒤 방장의 점수(초). 20초에 맞혔고 틀린 하나마다 300초다. */
        final int hostScore;

        FirstResult(Verdict verdict, int hostWrongCount, int hostScore) {
            this.verdict = verdict;
            this.hostWrongCount = hostWrongCount;
            this.hostScore = hostScore;
        }

        Request request(FinishRace race, long submissionId) {
            return this == GIVEN_UP ? race.giveUp(submissionId) : race.judge(submissionId, verdict);
        }
    }

    static Stream<Arguments> resultVariantsAndFirstResults() {
        return Stream.of(Variant.PESSIMISTIC, Variant.CONDITIONAL, Variant.OPTIMISTIC, Variant.NAIVE_RESULT)
                .flatMap(variant -> Arrays.stream(FirstResult.values()).map(first -> Arguments.of(variant, first)));
    }

    /**
     * 한 사람의 결과 둘이 겹친 뒤 상대가 기권한다(쓰기 치우침, BattleFinisher#reviewResult). 상대는 5초에 맞혀 두었다. 방장이
     * 10초에 낸 제출(WA, 또는 DLQ로 간 SYSTEM_ERROR)과 20초에 낸 제출(AC)의 결과가 함께 반영된다. 앞의 결과는 대결 확인까지 마친
     * 뒤 커밋 직전에 붙잡아 두고, 그사이 뒤의 결과를 반영한다. 뒤의 결과는 앞의 것을 채점 중으로 본다(커밋 전이다). 뒤의 결과가
     * 커밋했거나 대결 행을 기다리기 시작하면 앞의 것을 커밋한다. 둘 다 커밋된 뒤에야 상대가 기권하고, 확인이 한 번 돈다.
     *
     * <p>세 방법은 매번 맞는다. 채점 결과는 커밋하기 전에 대결 행을 쥐므로 뒤의 결과가 앞의 것을 기다렸다가 둘 다 보고
     * BOTH_SOLVED로 끝낸다(5초인 상대가 이긴다). 기권은 BATTLE_OVER다. NAIVE_RESULT는 매번 틀린다. 뒤의 결과는 "바꿀 것이
     * 없다"며 행을 잡지 않고 커밋했고, 앞의 결과는 뒤의 것을 보기 전에 확인을 마쳤다. 둘 다 반영됐는데 방장의 성적에 정답이
     * 없고 대결은 진행 중이다. 그 틈의 기권이 받아들여져 방장이 기권승을 얻고, 방장의 정답은 끝내 성적에 들어가지 않는다. 두
     * 결과가 다 커밋된 뒤에 시작한 기권이라 실제로 일어난 순서를 지키는 직렬 순서로는 나오지 않는 끝이다. 정답지는 순서만
     * 보므로 "WA, 기권, AC"의 결과로 받아들인다. 그래서 바란 끝(BOTH_SOLVED)과 다르다는 것으로만 걸린다.
     */
    @ParameterizedTest(name = "{0}, first result {1}")
    @MethodSource("resultVariantsAndFirstResults")
    void twoResultsOfOnePlayerAppliedTogetherAreBothSeenBeforeALaterForfeit(Variant variant, FirstResult first)
            throws Exception {
        race.use(variant);
        for (int run = 0; run < RUNS; run++) {
            Round r = race.newRound();
            Instant t = r.startsAt();
            long guestRight = race.pending(r.guest(), r.battleId(), t.plusSeconds(5));
            long hostFirst = race.pending(r.host(), r.battleId(), t.plusSeconds(10));
            long hostSecond = race.pending(r.host(), r.battleId(), t.plusSeconds(20));
            Instant now = clock.advanceTo(t.plusSeconds(30));
            race.judgeNow(guestRight, Verdict.AC); // 방장의 제출이 채점 중이라 끝나지 않는다
            assertThat(repository.find(r.battleId()).orElseThrow().status()).isEqualTo(BattleStatus.IN_PROGRESS);
            List<BattleSubmission> startSubmissions = repository.findSubmissions(r.battleId());

            HeldTransaction firstResult = race.applyAndHold(first.request(race, hostFirst), hostFirst);
            Future<String> secondResult = race.inBackground(race.judge(hostSecond, Verdict.AC));
            race.awaitDoneOrWaitingForTheBattleRow(secondResult, r.battleId(), firstResult.connectionId());
            firstResult.commit();
            firstResult.await();
            assertThat(secondResult.get(ROUND_TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo(FinishRace.JUDGED);
            Battle afterResults = repository.find(r.battleId()).orElseThrow();
            Participant hostAfterResults = race.participant(r.battleId(), r.host().id());

            // 두 결과가 다 커밋됐다. 이제 상대가 기권하고, 확인이 한 번 돈다(1초 뒤의 스케줄러).
            String forfeit = FinishRace.call(race.forfeit(r.guest(), r.battleId()));
            race.checkAfterTheRace(r.battleId());

            Prepared prepared = new Prepared(Scenario.S6_TWO_RESULTS_AT_ONCE, r, now, List.of(),
                    List.of(new Judge(hostFirst, first.verdict), new Judge(hostSecond, Verdict.AC),
                            new Forfeit(r.guest().id())),
                    Expected.finished(FinishReason.BOTH_SOLVED, r.guest().id()));
            Observation observation = race.observe(variant + " " + first + " run " + run, prepared,
                    BattleStatus.IN_PROGRESS, startSubmissions, forfeitOnly(forfeit, race.finishedBy(r.battleId())));
            log.info("{}: after both results {} host solved={} wrong={}, forfeit {}, end {}", observation.label(),
                    afterResults.status(), hostAfterResults.solved(), hostAfterResults.wrongCount(), forfeit,
                    observation.actual());
            if (variant.naive()) {
                // 틀린다: 두 결과가 다 커밋됐는데 방장의 정답이 성적에 없고 대결은 진행 중이었다. 그 틈의 기권으로 끝났다.
                assertThat(afterResults.status()).isEqualTo(BattleStatus.IN_PROGRESS);
                assertThat(hostAfterResults.solved()).isFalse();
                assertThat(forfeit).isEqualTo(FORFEITED_BY + r.guest().id());
                assertThat(observation.battle())
                        .extracting(Battle::status, Battle::finishReason, Battle::winnerUserId)
                        .containsExactly(BattleStatus.FINISHED, FinishReason.FORFEIT, r.host().id());
                assertThat(race.participant(r.battleId(), r.host().id()).solved()).isFalse();
                assertThat(observation.race().finishedBy()).isEqualTo(FinishedBy.FORFEIT);
                assertThat(observation.violations()).containsOnlyKeys(Violation.NOT_EXPECTED);
                assertThat(observation.serial()).contains(observation.actual());
                continue;
            }
            // 확인 없이 결과만으로 끝났다(스케줄러는 멈춰 있고, 확인은 기권 뒤에야 돌았다).
            assertThat(afterResults)
                    .extracting(Battle::status, Battle::finishReason, Battle::winnerUserId)
                    .containsExactly(BattleStatus.FINISHED, FinishReason.BOTH_SOLVED, r.guest().id());
            assertThat(hostAfterResults)
                    .extracting(Participant::solved, Participant::wrongCount, Participant::scoreSeconds)
                    .containsExactly(true, first.hostWrongCount, first.hostScore);
            assertThat(forfeit).isEqualTo(REFUSED + ErrorCode.BATTLE_OVER);
            assertThat(observation.race().finishedBy()).isEqualTo(FinishedBy.RESULT);
            assertThat(observation.violations()).as("%s: what went wrong", observation.label()).isEmpty();
        }
    }

    /** FINISHING에서 겹치는 마지막 두 결과 중 커밋 직전에 붙잡아 둘 것. */
    enum HeldResult {
        /** 방장의 CE. 벌점이 없어 성적을 바꾸지 않는다. */
        HOST_CE,
        /** 상대의 WA. 틀린 수가 1이 된다. */
        GUEST_WA
    }

    static Stream<Arguments> resultVariantsAndHeldResults() {
        return Stream.of(Variant.PESSIMISTIC, Variant.CONDITIONAL, Variant.OPTIMISTIC, Variant.NAIVE_RESULT)
                .flatMap(variant -> Arrays.stream(HeldResult.values()).map(held -> Arguments.of(variant, held)));
    }

    /**
     * 시간이 끝나 FINISHING인 대결의 마지막 두 결과(방장의 CE, 상대의 WA)가 겹친다. 하나를 대결 확인까지 마친 뒤 커밋 직전에
     * 붙잡아 두고 다른 하나를 반영한다. 다른 하나가 커밋했거나 대결 행을 기다리기 시작하면 붙잡은 것을 커밋한다. 확인은 돌리지
     * 않는다(스케줄러는 멈춰 있다).
     *
     * <p>세 방법은 매번 결과만으로 끝낸다. 뒤의 결과가 앞의 것을 기다렸다가 둘 다 보고 TIME_UP(무승부)으로 끝낸다. NAIVE_RESULT는
     * 매번 늦다. CE는 바꿀 것이 없으니 행을 잡지 않고, 둘 다 상대를 채점 중으로 본 채 커밋해서 FINISHING에 남는다. 그 뒤의
     * 확인이 끝낸다(실제로는 최대 1초 뒤).
     */
    @ParameterizedTest(name = "{0}, held {1}")
    @MethodSource("resultVariantsAndHeldResults")
    void theLastTwoResultsOfAFinishingBattleFinishItWithoutACheck(Variant variant, HeldResult held) throws Exception {
        race.use(variant);
        for (int run = 0; run < RUNS; run++) {
            Round r = race.newRound();
            long hostLast = race.pending(r.host(), r.battleId(), r.endsAt().minusSeconds(100));
            long guestLast = race.pending(r.guest(), r.battleId(), r.endsAt().minusSeconds(50));
            Instant now = clock.advanceTo(r.endsAt());
            referee.checkInNewTransaction(r.battleId());
            assertThat(repository.find(r.battleId()).orElseThrow().status()).isEqualTo(BattleStatus.FINISHING);
            List<BattleSubmission> startSubmissions = repository.findSubmissions(r.battleId());

            boolean holdHost = held == HeldResult.HOST_CE;
            Request hostResult = race.judge(hostLast, Verdict.CE);
            Request guestResult = race.judge(guestLast, Verdict.WA);
            HeldTransaction heldResult = race.applyAndHold(holdHost ? hostResult : guestResult,
                    holdHost ? hostLast : guestLast);
            Future<String> otherResult = race.inBackground(holdHost ? guestResult : hostResult);
            race.awaitDoneOrWaitingForTheBattleRow(otherResult, r.battleId(), heldResult.connectionId());
            heldResult.commit();
            heldResult.await();
            assertThat(otherResult.get(ROUND_TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo(FinishRace.JUDGED);

            Battle afterResults = repository.find(r.battleId()).orElseThrow();
            log.info("{} held {} run {}: after both results {} {}", variant, held, run, afterResults.status(),
                    afterResults.finishReason());
            if (variant.naive()) {
                // 늦다: 두 결과가 다 반영됐는데 끝나지 않았다. 다음 확인이 끝낸다.
                assertThat(afterResults.status()).isEqualTo(BattleStatus.FINISHING);
                assertThat(messages.toBattle(r.battleId(), "BATTLE_FINISHED")).isEmpty();
                race.checkAfterTheRace(r.battleId());
                assertThat(race.finishedBy(r.battleId())).isEqualTo(FinishedBy.CHECK_AFTER_RACE);
            } else {
                // 확인 없이 결과만으로 끝났다.
                assertThat(afterResults.status()).isEqualTo(BattleStatus.FINISHED);
                assertThat(race.finishedBy(r.battleId())).isEqualTo(FinishedBy.RESULT);
            }
            Prepared prepared = new Prepared(Scenario.S6_TWO_RESULTS_AT_ONCE, r, now, List.of(),
                    List.of(new Judge(hostLast, Verdict.CE), new Judge(guestLast, Verdict.WA)),
                    Expected.finished(FinishReason.TIME_UP, null));
            Observation observation = race.observe(variant + " held " + held + " run " + run, prepared,
                    BattleStatus.FINISHING, startSubmissions, new Race(List.of(), 0, Counters.NONE,
                            race.finishedBy(r.battleId())));
            assertThat(observation.violations()).as("%s: what went wrong", observation.label()).isEmpty();
        }
    }

    /**
     * 채점 결과가 첫 잡기를 놓친 뒤 다시 할 때도 대결 행을 쥐는지 본다. 조건부 UPDATE는 0행 뒤에 다시 읽고 다시 잡는 길이고,
     * 낙관적 락은 충돌 뒤에 다시 하는 시도다(위의 두 테스트는 첫 잡기만 지난다). 시간이 끝났는데 아직 확인이 돌지 않아
     * IN_PROGRESS다. 방장의 마지막 제출(CE)과 상대의 마지막 제출(WA)이 채점 중이다.
     * <ol>
     *   <li>방장의 CE 결과가 "FINISHING으로 바꾼다"로 정하고 그 잡기 바로 앞에서 멈춘다.</li>
     *   <li>확인이 FINISHING으로 바꾸고 커밋한다.</li>
     *   <li>상대의 WA 결과가 DONE을 쓰고 방장의 CE를 채점 중으로 본 채 정한 뒤, 잡기(version만 올리기) 바로 앞에서 멈춘다.</li>
     *   <li>방장의 잡기를 놓아준다. 기다리지 않고 0행이다. 다시 읽으니 FINISHING이고 상대의 WA는 아직 채점 중이라(커밋 전) 바꿀
     *       것이 없다. 그래도 채점 결과라서 행을 잡고(조건부 UPDATE는 touch, 낙관적 락은 version 비교) 커밋 직전에 멈춘다.</li>
     *   <li>상대의 잡기를 놓아준다. 방장이 쥔 행을 기다리다가, 방장이 커밋하면 둘 다 보고 TIME_UP(무승부)으로 끝낸다.</li>
     * </ol>
     * 다시 할 때의 잡기를 빼면(확인처럼 바꿀 것이 없으면 아무것도 쓰지 않으면) 상대는 기다리지 않고 방장을 채점 중으로 본 채
     * 커밋한다. 두 결과가 다 반영됐는데 FINISHING에 남고 그 뒤의 확인이 끝낸다. NAIVE_RESULT는 매번 그렇다.
     */
    @ParameterizedTest
    @EnumSource(value = Variant.class, names = {"CONDITIONAL", "OPTIMISTIC", "NAIVE_RESULT"})
    void aResultWhoseFirstClaimMissesStillHoldsTheRowWhenItTriesAgain(Variant variant) throws Exception {
        race.use(variant);
        for (int run = 0; run < RUNS; run++) {
            Round r = race.newRound();
            long hostLast = race.pending(r.host(), r.battleId(), r.endsAt().minusSeconds(100));
            long guestLast = race.pending(r.guest(), r.battleId(), r.endsAt().minusSeconds(50));
            Instant now = clock.advanceTo(r.endsAt());
            List<BattleSubmission> startSubmissions = repository.findSubmissions(r.battleId());
            FinishStats.Snapshot before = stats.snapshot();

            CountDownLatch hostAtClaim = new CountDownLatch(1);
            CountDownLatch hostProceed = race.hold();
            finishers.use(pausedCopyOf(variant, Claim.START_FINISHING, hostAtClaim, hostProceed));
            HeldTransaction hostResult = race.startAndHold(race.judge(hostLast, Verdict.CE), hostLast);
            assertThat(hostAtClaim.await(BattleClient.TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();

            race.use(variant);
            referee.checkInNewTransaction(r.battleId());
            assertThat(repository.find(r.battleId()).orElseThrow().status()).isEqualTo(BattleStatus.FINISHING);

            CountDownLatch guestAtClaim = new CountDownLatch(1);
            CountDownLatch guestProceed = race.hold();
            finishers.use(pausedCopyOf(variant, Claim.TOUCH, guestAtClaim, guestProceed));
            Future<String> guestResult = race.inBackground(race.judge(guestLast, Verdict.WA));
            assertThat(guestAtClaim.await(BattleClient.TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
            race.use(variant);

            hostProceed.countDown();
            hostResult.awaitWork();
            guestProceed.countDown();
            race.awaitDoneOrWaitingForTheBattleRow(guestResult, r.battleId(), hostResult.connectionId());
            boolean guestWaited = !guestResult.isDone();
            hostResult.commit();
            hostResult.await();
            assertThat(guestResult.get(ROUND_TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo(FinishRace.JUDGED);

            Battle afterResults = repository.find(r.battleId()).orElseThrow();
            FinishStats.Snapshot counted = stats.snapshot().minus(before);
            log.info("{} run {}: guest waited for the host's row {}, after both results {} {}, {}", variant, run,
                    guestWaited, afterResults.status(), afterResults.finishReason(), counted);
            // 방장의 첫 잡기가 정말 놓쳤고 다시 하는 길을 지났다(센 값은 api 전체의 것이라 이 대결이 반드시 더한 만큼만 본다).
            if (variant == Variant.OPTIMISTIC) {
                assertThat(counted.optimisticConflicts()).isPositive();
                assertThat(counted.optimisticRetries()).isPositive();
            } else {
                assertThat(counted.conditionalZeroRowClaims()).isPositive();
            }
            if (variant.naive()) {
                // 늦다: 방장은 다시 읽은 뒤 바꿀 것이 없다며 행을 잡지 않았고, 상대는 기다리지 않고 방장을 채점 중으로 본 채
                // 커밋했다. 두 결과가 다 반영됐는데 FINISHING이다. 그 뒤의 확인이 끝낸다.
                assertThat(guestWaited).isFalse();
                assertThat(afterResults.status()).isEqualTo(BattleStatus.FINISHING);
                assertThat(messages.toBattle(r.battleId(), "BATTLE_FINISHED")).isEmpty();
                race.checkAfterTheRace(r.battleId());
                assertThat(race.finishedBy(r.battleId())).isEqualTo(FinishedBy.CHECK_AFTER_RACE);
            } else {
                assertThat(guestWaited).as("the guest's result waited for the row the host's result held").isTrue();
                assertThat(afterResults.status()).isEqualTo(BattleStatus.FINISHED);
                assertThat(race.finishedBy(r.battleId())).isEqualTo(FinishedBy.RESULT);
            }
            Prepared prepared = new Prepared(Scenario.S6_TWO_RESULTS_AT_ONCE, r, now, List.of(),
                    List.of(new Judge(hostLast, Verdict.CE), new Judge(guestLast, Verdict.WA)),
                    Expected.finished(FinishReason.TIME_UP, null));
            Observation observation = race.observe(variant + " missed claim run " + run, prepared,
                    BattleStatus.IN_PROGRESS, startSubmissions, new Race(List.of(), 0, Counters.NONE,
                            race.finishedBy(r.battleId())));
            assertThat(observation.violations()).as("%s: what went wrong", observation.label()).isEmpty();
        }
    }

    /** 멈출 곳. 대결 행을 잡는 문장 중 하나이고, 조건부 UPDATE의 것과 낙관적 락의 것(version 조건)을 함께 가리킨다. */
    enum Claim {
        /** FINISHING으로 바꾸기(startFinishing). */
        START_FINISHING,
        /** version만 올리기(touch). */
        TOUCH
    }

    /**
     * variant의 방법을 하나 더 만든다. 그 저장소는 claim의 첫 문장 앞에서 한 번만 멈춘다. 멈추면 reached를 풀고 proceed를
     * 기다린다. 이 방법을 쓰는 동안 시작한 트랜잭션만 멈춘다(BattleFinishers#use).
     */
    private BattleFinisher pausedCopyOf(Variant variant, Claim claim, CountDownLatch reached, CountDownLatch proceed) {
        AtomicBoolean paused = new AtomicBoolean();
        BattleRepository pausing = new BattleRepository(jdbcClient) {
            @Override
            public int startFinishing(long battleId) {
                pauseAt(Claim.START_FINISHING);
                return super.startFinishing(battleId);
            }

            @Override
            public int startFinishing(long battleId, long expectedVersion) {
                pauseAt(Claim.START_FINISHING);
                return super.startFinishing(battleId, expectedVersion);
            }

            @Override
            public int touch(long battleId) {
                pauseAt(Claim.TOUCH);
                return super.touch(battleId);
            }

            @Override
            public int touch(long battleId, long expectedVersion) {
                pauseAt(Claim.TOUCH);
                return super.touch(battleId, expectedVersion);
            }

            private void pauseAt(Claim at) {
                if (at == claim && paused.compareAndSet(false, true)) {
                    reached.countDown();
                    FinishRace.awaitLatch(proceed);
                }
            }
        };
        return switch (variant) {
            case CONDITIONAL -> new ConditionalFinisher(pausing, notifier, battleClock, properties, stats);
            case OPTIMISTIC -> new OptimisticFinisher(pausing, notifier, battleClock, properties, stats);
            case NAIVE_RESULT -> new NaiveFinishers.NaiveResultFinisher(pausing, notifier, battleClock, properties, stats);
            default -> throw new IllegalArgumentException("No paused copy of " + variant);
        };
    }

    /**
     * 조건부 UPDATE를 api 두 대에서 돌리는데 한 대(Y)의 시계가 50ms 늦다. 방장은 10초에 맞혔고, 상대의 앞 제출(60초)이 채점
     * 중이다. 종료 100ms 전에 Y가 상대의 WA 결과를 반영하며 "상대가 이제 이길 수 없다"로 정하고, 끝내기를 잡는 UPDATE 바로 앞에서
     * 멈춘다. 그사이 상대가 종료 20ms 전에 다시 내고(채점은 붙잡아 둔다), 종료 시각에 다른 서버(X)의 확인이 FINISHING으로
     * 바꾼다. 그 뒤에 Y의 잡기를 놓아준다.
     *
     * <p>잡기의 조건이 읽은 상태(IN_PROGRESS)라서 0행이다. Y는 다시 읽고 FINISHING에서 상대의 WA만 적는다. 대결은 FINISHING으로
     * 남고, Y로 온 기권도 X로 온 기권도 BATTLE_OVER다. 잡기의 조건이 {@code status IN ('IN_PROGRESS', 'FINISHING')}이면 Y가
     * FINISHING을 잡은 뒤 제 시계로 "아직 시간이 남았다"며 IN_PROGRESS로 되돌리고, Y로 온 기권을 받는다.
     */
    @Test
    void aConditionalFinishClaimOnALaggingClockNeverMovesTheStatusBack() throws Exception {
        finishers.use(FinishStrategy.CONDITIONAL);
        Round r = race.newRound();
        long guestFirst = race.pending(r.guest(), r.battleId(), r.startsAt().plusSeconds(60));
        long hostRight = race.pending(r.host(), r.battleId(), r.startsAt().plusSeconds(10));
        clock.advanceTo(r.startsAt().plusSeconds(70));
        race.judgeNow(hostRight, Verdict.AC); // 상대의 제출이 채점 중이라 끝나지 않는다
        assertThat(repository.find(r.battleId()).orElseThrow().status()).isEqualTo(BattleStatus.IN_PROGRESS);
        clock.advanceTo(r.endsAt().minusMillis(100));

        CountDownLatch atClaim = new CountDownLatch(1);
        CountDownLatch proceed = race.hold();
        BattleRepository pausedBeforeTheClaim = new BattleRepository(jdbcClient) {
            @Override
            public int finishFrom(long battleId, BattleStatus expectedStatus, @Nullable Long winnerUserId,
                    FinishReason reason, Instant finishedAt) {
                atClaim.countDown();
                FinishRace.awaitLatch(proceed);
                return super.finishFrom(battleId, expectedStatus, winnerUserId, reason, finishedAt);
            }
        };
        BattleClock lagging = new BattleClock(Clock.offset(clock, Duration.ofMillis(-50)));
        ConditionalFinisher serverY = new ConditionalFinisher(pausedBeforeTheClaim, notifier, lagging, properties, stats);

        finishers.use(serverY);
        Future<String> resultOnY = race.inBackground(race.judge(guestFirst, Verdict.WA));
        assertThat(atClaim.await(BattleClient.TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        finishers.use(FinishStrategy.CONDITIONAL); // 이제부터는 서버 X다

        String code = FakeWorker.uniqueCode("guest-last-moment");
        CountDownLatch judging = race.holdJudging(code);
        clock.advanceTo(r.endsAt().minusMillis(20));
        battleService.submit(r.guest().id(), r.battleId(), code);
        clock.advanceTo(r.endsAt());
        referee.checkInNewTransaction(r.battleId());
        assertThat(repository.find(r.battleId()).orElseThrow().status()).isEqualTo(BattleStatus.FINISHING);
        FinishStats.Snapshot before = stats.snapshot();

        proceed.countDown();
        assertThat(resultOnY.get(ROUND_TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo(FinishRace.JUDGED);
        assertThat(repository.find(r.battleId()).orElseThrow().status()).isEqualTo(BattleStatus.FINISHING);
        assertThat(race.participant(r.battleId(), r.guest().id()).wrongCount()).isEqualTo(1);
        assertThat(stats.snapshot().minus(before).conditionalZeroRowClaims()).isPositive();

        finishers.use(serverY);
        assertThat(FinishRace.call(race.forfeit(r.host(), r.battleId()))).isEqualTo(REFUSED + ErrorCode.BATTLE_OVER);
        finishers.use(FinishStrategy.CONDITIONAL);
        assertThat(FinishRace.call(race.forfeit(r.host(), r.battleId()))).isEqualTo(REFUSED + ErrorCode.BATTLE_OVER);
        assertThat(messages.toBattle(r.battleId(), "BATTLE_FINISHED")).isEmpty();

        // 상대의 마지막 제출(종료 20ms 전)의 결과(AC)가 오면 그 결과가 끝낸다. 둘 다 맞혔고 10초인 방장이 이긴다.
        judging.countDown();
        await().atMost(BattleClient.TIMEOUT)
                .until(() -> messages.toBattle(r.battleId(), "BATTLE_FINISHED").size() == 1);
        assertThat(repository.find(r.battleId()).orElseThrow())
                .extracting(Battle::status, Battle::finishReason, Battle::winnerUserId)
                .containsExactly(BattleStatus.FINISHED, FinishReason.BOTH_SOLVED, r.host().id());
    }

    /**
     * 낙관적 락이 시도를 다 쓰면 채점 결과를 받는 쪽은 예외 없이 그만둔다. 결과(DONE)는 커밋되고, 그 결과로 바뀐 성적은 다음
     * 확인이 적는다. 시도를 한 번으로 줄인 낙관적 락으로, 결과를 반영하는 쪽이 읽은 뒤 상대의 제출이 version을 올리게 만든다.
     */
    @Test
    void anOptimisticReviewThatRunsOutOfAttemptsGivesUpWithoutThrowing() throws Exception {
        finishers.use(new OptimisticFinisher(repository, notifier, battleClock, properties, stats, 1));
        Round r = race.newRound();
        long hostRight = race.pending(r.host(), r.battleId(), r.startsAt().plusSeconds(10));
        clock.advanceTo(r.startsAt().plusSeconds(20));
        String guestCode = FakeWorker.uniqueCode("guest-keeps-trying");
        race.holdJudging(guestCode);
        HeldTransaction guestSubmit = race.openSubmit(r.guest(), r.battleId(), guestCode, true);
        FinishStats.Snapshot before = stats.snapshot();

        // 결과를 반영하는 쪽은 상대의 새 제출을 못 본 채(커밋 전) "상대가 이제 이길 수 없다"로 정하고, 제출이 잡은 행을 기다린다.
        Future<?> result = race.inBackground(() -> {
            race.judgeNow(hostRight, Verdict.AC);
            return null;
        });
        race.awaitWaitingForTheBattleRow(r.battleId(), guestSubmit.connectionId());
        guestSubmit.commit();
        guestSubmit.await();
        result.get(ROUND_TIMEOUT.toSeconds(), TimeUnit.SECONDS); // 예외 없이 끝난다

        // 한 번만 해 보는 낙관적 락이라 다시 시도는 없고, 충돌과 그만둠이 하나씩 늘었다(다른 대결의 것이 더해질 수는 있다).
        FinishStats.Snapshot counted = stats.snapshot().minus(before);
        assertThat(counted.optimisticConflicts()).isPositive();
        assertThat(counted.optimisticGiveUps()).isPositive();
        assertThat(counted.optimisticRetries()).isZero();
        assertThat(repository.findSubmissions(r.battleId()))
                .filteredOn(submission -> submission.id() == hostRight)
                .singleElement()
                .satisfies(submission -> assertThat(submission.status()).isEqualTo(SubmissionStatus.DONE));
        assertThat(repository.find(r.battleId()).orElseThrow().status()).isEqualTo(BattleStatus.IN_PROGRESS);
        assertThat(race.participant(r.battleId(), r.host().id()).solved()).isFalse();

        // 다음 확인(시도를 줄이지 않은 낙관적 락)이 성적을 적는다. 상대의 새 제출이 채점 중이라 끝내지는 않는다.
        finishers.use(FinishStrategy.OPTIMISTIC);
        referee.checkInNewTransaction(r.battleId());
        assertThat(race.participant(r.battleId(), r.host().id()))
                .extracting(Participant::solved, Participant::scoreSeconds)
                .containsExactly(true, 10);
        assertThat(repository.find(r.battleId()).orElseThrow().status()).isEqualTo(BattleStatus.IN_PROGRESS);
        assertThat(messages.toBattle(r.battleId(), "BATTLE_FINISHED")).isEmpty();
    }

    /**
     * 낙관적 락의 채점 결과가 시도를 다 써서 그만둔 틈에 온 기권. 상대는 5초에 맞혀 두었다. 방장의 10초 정답 결과를 시도를 한
     * 번으로 줄인 낙관적 락으로 반영하는데, 그 쓰기가 방장의 새 제출(커밋 전, version을 올렸다)을 기다렸다가 0행이 되어 그만둔다.
     * 방장의 정답은 DONE으로 커밋됐지만 성적에 없고, 둘 다 맞혔는데 대결은 진행 중이다.
     *
     * <p>그 뒤 상대가 기권한다. 기권은 성적을 다시 매겨 보고 종료 규칙이 이미 대결을 끝낸다(둘 다 맞힘)는 것을 안다. 받으면 두
     * 사람이 다 맞힌 성적으로 기권승(방장 승)이 되는데, 둘 다 맞힌 순서라면 그 전에 끝났어야 하므로 어떤 직렬 순서로도 나오지 않는
     * 끝이다. 그래서 확인이 하듯 BOTH_SOLVED로 끝내고(5초인 상대가 이긴다) 그 끝내기를 커밋한 뒤 BATTLE_OVER로 답한다. 종료
     * 소식은 그 기권이 커밋한 뒤 바로 나가고, 다음 확인은 바꿀 것이 없다.
     */
    @Test
    void anOptimisticForfeitIsRefusedWhenTheRulesAlreadyEndTheBattle() throws Exception {
        finishers.use(new OptimisticFinisher(repository, notifier, battleClock, properties, stats, 1));
        Round r = race.newRound();
        Instant t = r.startsAt();
        long guestRight = race.pending(r.guest(), r.battleId(), t.plusSeconds(5));
        long hostRight = race.pending(r.host(), r.battleId(), t.plusSeconds(10));
        clock.advanceTo(t.plusSeconds(20));
        race.judgeNow(guestRight, Verdict.AC); // 방장의 제출이 채점 중이라 끝나지 않는다
        String hostCode = FakeWorker.uniqueCode("host-submits-again");
        race.holdJudging(hostCode);
        HeldTransaction hostSubmit = race.openSubmit(r.host(), r.battleId(), hostCode, true);
        FinishStats.Snapshot before = stats.snapshot();

        Future<?> result = race.inBackground(() -> {
            race.judgeNow(hostRight, Verdict.AC);
            return null;
        });
        race.awaitWaitingForTheBattleRow(r.battleId(), hostSubmit.connectionId());
        hostSubmit.commit();
        hostSubmit.await();
        result.get(ROUND_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        assertThat(stats.snapshot().minus(before).optimisticGiveUps()).isPositive();
        Battle afterGivingUp = repository.find(r.battleId()).orElseThrow();
        assertThat(afterGivingUp.status()).isEqualTo(BattleStatus.IN_PROGRESS);
        assertThat(race.participant(r.battleId(), r.host().id()).solved()).isFalse();

        finishers.use(FinishStrategy.OPTIMISTIC);
        assertThat(FinishRace.call(race.forfeit(r.guest(), r.battleId()))).isEqualTo(REFUSED + ErrorCode.BATTLE_OVER);
        // 거절했지만 그 기권의 트랜잭션이 규칙대로 끝냈고, 그 끝내기는 커밋됐다. 그만둔 결과의 성적도 그때 적혔다.
        Battle afterForfeit = repository.find(r.battleId()).orElseThrow();
        assertThat(afterForfeit)
                .extracting(Battle::status, Battle::finishReason, Battle::winnerUserId)
                .containsExactly(BattleStatus.FINISHED, FinishReason.BOTH_SOLVED, r.guest().id());
        assertThat(race.participant(r.battleId(), r.host().id()))
                .extracting(Participant::solved, Participant::scoreSeconds)
                .containsExactly(true, 10);
        List<Map<String, Object>> finishMessages = messages.toBattle(r.battleId(), "BATTLE_FINISHED");
        assertThat(finishMessages).hasSize(1);
        assertThat(finishMessages.getFirst().get("finishReason")).isEqualTo(FinishReason.BOTH_SOLVED.name());
        assertThat(BattleClient.longOf(finishMessages.getFirst(), "winnerUserId")).isEqualTo(r.guest().id());
        assertThat(race.finishedBy(r.battleId())).isEqualTo(FinishedBy.FORFEIT);

        referee.checkInNewTransaction(r.battleId());
        assertThat(repository.find(r.battleId()).orElseThrow()).isEqualTo(afterForfeit);
        assertThat(messages.toBattle(r.battleId(), "BATTLE_FINISHED")).hasSize(1);
    }

    /** 따라잡을 수 없음이 막 맞은 틈에 기권하는 사람. 진 사람(방장)이거나 규칙으로 이기는 사람(상대)이다. */
    enum Forfeiter {
        LOSER,
        WINNER_BY_RULES;

        Player of(Round round) {
            return this == LOSER ? round.host() : round.guest();
        }
    }

    static Stream<Arguments> strategiesAndForfeiters() {
        return Arrays.stream(FinishStrategy.values())
                .flatMap(strategy -> Arrays.stream(Forfeiter.values()).map(who -> Arguments.of(strategy, who)));
    }

    /**
     * 따라잡을 수 없음이 시간이 흘러 막 맞았는데 아직 확인이 돌지 않은 틈(1초 안쪽)에 한 사람이 기권한다. 상대는 5초에 틀리고
     * 10초에 맞혀 310점이다. 310초가 되면 방장은 지금 맞혀도 310점이라 이길 수 없다(점수가 같으면 먼저 맞힌 쪽이 이긴다). 확인은
     * 돌지 않았다(스케줄러는 멈춰 있다).
     *
     * <p>비관적 락과 조건부 UPDATE는 기권을 받는다(기권이 그 확인보다 먼저인 순서). 기권한 사람의 상대가 이긴다(FORFEIT).
     * 낙관적 락은 다시 매긴 성적으로 규칙이 이미 끝낸다는 것을 알고, 그 끝내기(OPPONENT_CANNOT_WIN, 상대 승)를 커밋한 뒤
     * 409(BATTLE_OVER)로 답한다(확인이 기권보다 먼저인 순서). 진 사람(방장)이 기권하면 어느 방법이든 상대가 이긴다. 규칙으로
     * 이기는 상대가 기권하면 방법이 승자를 가른다. 앞의 둘은 방장에게 기권승을 주고, 낙관적 락에서는 기권한 상대가 그대로
     * 이긴다. 둘 다 같은 일을 하나씩 한 어떤 순서의 결과다.
     *
     * <p>어느 방법이든 기권이 BATTLE_OVER를 받았다면 대결은 그때 이미 DB에서 끝났고 종료 소식도 하나 나갔다. 그래서 그 뒤의
     * 제출과 같은 기권은 거절되고 확인은 바꿀 것이 없다. 끝내기를 쓰지 않고 거절만 하면 진 사람이 그 틈에 낸 제출이 받아들여지고
     * (채점 중인 제출이 있으면 따라잡을 수 없음이 아니다), 다음 확인은 끝내지 않고, 같은 기권을 다시 보내면 받아들여진다.
     *
     * <p>첫 기권은 HTTP로 보낸다. 거절이 409와 code로 나가는 것과, 그 예외로 트랜잭션이 롤백되지 않는 것(BattleService#forfeit의
     * noRollbackFor, 그 안쪽에는 트랜잭션 프록시가 없다)을 함께 본다.
     */
    @ParameterizedTest(name = "{0}, {1} forfeits")
    @MethodSource("strategiesAndForfeiters")
    void aForfeitJustAfterTheLoserCannotWinByTimeIsRefusedOnlyOverACommittedEnd(FinishStrategy strategy, Forfeiter who)
            throws Exception {
        race.use(Variant.of(strategy));
        Round r = race.newRound();
        Player forfeiter = who.of(r);
        Instant t = r.startsAt();
        long guestWrong = race.pending(r.guest(), r.battleId(), t.plusSeconds(5));
        long guestRight = race.pending(r.guest(), r.battleId(), t.plusSeconds(10));
        clock.advanceTo(t.plusSeconds(20));
        race.judgeNow(guestWrong, Verdict.WA);
        race.judgeNow(guestRight, Verdict.AC); // 방장이 지금 맞히면 20초라 아직 이길 수 있다
        Instant now = clock.advanceTo(t.plusSeconds(310));
        assertThat(repository.find(r.battleId()).orElseThrow().status()).isEqualTo(BattleStatus.IN_PROGRESS);
        List<BattleSubmission> startSubmissions = repository.findSubmissions(r.battleId());

        String forfeit = FinishRace.call(race.forfeitOverHttp(forfeiter, r.battleId()));
        assertARefusalStandsOnACommittedEnd(forfeit, r.battleId());
        boolean refused = strategy == FinishStrategy.OPTIMISTIC;
        assertThat(forfeit).isEqualTo(refused ? REFUSED + ErrorCode.BATTLE_OVER : FORFEITED_BY + forfeiter.id());
        FinishReason reason = refused ? FinishReason.OPPONENT_CANNOT_WIN : FinishReason.FORFEIT;
        // 규칙으로는 상대가 이긴다. 받아들여진 기권은 기권한 사람의 상대를 이기게 한다.
        long winner = refused || who == Forfeiter.LOSER ? r.guest().id() : r.host().id();
        Battle afterForfeit = repository.find(r.battleId()).orElseThrow();
        assertThat(afterForfeit)
                .extracting(Battle::status, Battle::finishReason, Battle::winnerUserId)
                .containsExactly(BattleStatus.FINISHED, reason, winner);
        assertThat(race.finishedBy(r.battleId())).isEqualTo(FinishedBy.FORFEIT);

        // 끝난 뒤의 제출, 1초 뒤의 확인, 같은 기권. 어느 것도 대결을 바꾸지 못한다.
        clock.advanceTo(t.plusSeconds(310).plusMillis(500));
        String code = FakeWorker.uniqueCode("after-the-end");
        race.holdJudging(code);
        assertThat(submitOrRefusal(r.host(), r.battleId(), code)).isEqualTo(REFUSED + ErrorCode.BATTLE_OVER);
        clock.advanceTo(t.plusSeconds(311));
        referee.checkInNewTransaction(r.battleId());
        String again = FinishRace.call(race.forfeit(forfeiter, r.battleId()));
        assertThat(again).isEqualTo(REFUSED + ErrorCode.BATTLE_OVER);
        assertARefusalStandsOnACommittedEnd(again, r.battleId());
        assertThat(repository.find(r.battleId()).orElseThrow()).isEqualTo(afterForfeit);

        Prepared prepared = new Prepared(Scenario.S4_MIXED, r, now, List.of(), List.of(new Forfeit(forfeiter.id())),
                Expected.finished(reason, winner));
        Observation observation = race.observe(strategy + " forfeit by the " + who + " when the loser cannot win",
                prepared, BattleStatus.IN_PROGRESS, startSubmissions,
                forfeitsOnly(List.of(forfeit, again), race.finishedBy(r.battleId())));
        assertThat(observation.violations()).as("%s: what went wrong", observation.label()).isEmpty();
    }

    /**
     * 같은 틈에서 기권이 진 사람의 제출과 겹친다. 방장이 310.2초에 낸 제출의 트랜잭션은 대결 행을 잠그고 제출을 넣은 채 커밋하지
     * 않았다. 그사이 방장이 기권한다. 세 방법 모두 기권이 대결 행을 기다리다가, 제출이 커밋되면 기권을 받는다(제출 뒤의 기권).
     * 낙관적 락의 기권은 커밋 전의 제출을 못 본 채 따라잡을 수 없음으로 끝내려다, 제출이 올린 version 때문에 0행이 되어 다시
     * 읽는다. 이제 방장의 제출이 채점 중이라 끝낼 때가 아니므로 기권을 받는다. 고치는 중에 둔 한 구현(규칙이 이미 끝낸다면
     * 아무것도 쓰지 않고 거절했다)은 쓰기 앞에서 바로 BATTLE_OVER로 답했는데, 제출이 커밋되자 대결은 이어졌고 같은 기권을 다시
     * 보내면 받아들여졌다.
     */
    @ParameterizedTest
    @EnumSource(FinishStrategy.class)
    void aForfeitOverlappingTheLosersSubmitInThatWindowWaitsForTheSubmitAndIsAccepted(FinishStrategy strategy)
            throws Exception {
        race.use(Variant.of(strategy));
        Round r = race.newRound();
        Instant t = r.startsAt();
        long guestWrong = race.pending(r.guest(), r.battleId(), t.plusSeconds(5));
        long guestRight = race.pending(r.guest(), r.battleId(), t.plusSeconds(10));
        clock.advanceTo(t.plusSeconds(20));
        race.judgeNow(guestWrong, Verdict.WA);
        race.judgeNow(guestRight, Verdict.AC);
        Instant now = clock.advanceTo(t.plusSeconds(310).plusMillis(200));
        List<BattleSubmission> startSubmissions = repository.findSubmissions(r.battleId());
        String code = FakeWorker.uniqueCode("loser-submits");
        race.holdJudging(code);
        HeldTransaction submit = race.openSubmit(r.host(), r.battleId(), code, true);
        FinishStats.Snapshot before = stats.snapshot();

        Future<String> forfeit = race.inBackground(race.forfeit(r.host(), r.battleId()));
        race.awaitDoneOrWaitingForTheBattleRow(forfeit, r.battleId(), submit.connectionId());
        assertThat(forfeit.isDone()).as("the forfeit was answered while the submit was still open").isFalse();
        submit.commit();
        submit.await();
        String first = forfeit.get(ROUND_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        assertARefusalStandsOnACommittedEnd(first, r.battleId());
        assertThat(first).isEqualTo(FORFEITED_BY + r.host().id());
        Battle afterForfeit = repository.find(r.battleId()).orElseThrow();
        assertThat(afterForfeit)
                .extracting(Battle::status, Battle::finishReason, Battle::winnerUserId)
                .containsExactly(BattleStatus.FINISHED, FinishReason.FORFEIT, r.guest().id());
        assertThat(race.finishedBy(r.battleId())).isEqualTo(FinishedBy.FORFEIT);
        if (strategy == FinishStrategy.OPTIMISTIC) {
            // 제출이 올린 version 때문에 끝내기가 0행이었고, 다시 읽어 기권을 받았다.
            assertThat(stats.snapshot().minus(before).optimisticConflicts()).isPositive();
        }

        String later = FakeWorker.uniqueCode("after-the-forfeit");
        race.holdJudging(later);
        assertThat(submitOrRefusal(r.host(), r.battleId(), later)).isEqualTo(REFUSED + ErrorCode.BATTLE_OVER);
        clock.advanceTo(t.plusSeconds(311));
        referee.checkInNewTransaction(r.battleId());
        String again = FinishRace.call(race.forfeit(r.host(), r.battleId()));
        assertThat(again).isEqualTo(REFUSED + ErrorCode.BATTLE_OVER);
        assertARefusalStandsOnACommittedEnd(again, r.battleId());
        assertThat(repository.find(r.battleId()).orElseThrow()).isEqualTo(afterForfeit);

        Prepared prepared = new Prepared(Scenario.S4_MIXED, r, now, List.of(),
                List.of(new Submit(submit.submissionId(), r.host().id(), now), new Forfeit(r.host().id())),
                Expected.finished(FinishReason.FORFEIT, r.guest().id()));
        Observation observation = race.observe(strategy + " forfeit overlapping the loser's submit", prepared,
                BattleStatus.IN_PROGRESS, startSubmissions, forfeitsOnly(List.of(first, again),
                        race.finishedBy(r.battleId())));
        assertThat(observation.violations()).as("%s: what went wrong", observation.label()).isEmpty();
    }

    /** 기권이 BATTLE_OVER를 받았다면 대결은 그때 이미 DB에서 끝났고 종료 소식도 정확히 하나 나갔다. */
    private void assertARefusalStandsOnACommittedEnd(String forfeitResponse, long battleId) {
        if (forfeitResponse.equals(REFUSED + ErrorCode.BATTLE_OVER)) {
            assertThat(repository.find(battleId).orElseThrow().status()).as("the battle behind a BATTLE_OVER")
                    .isEqualTo(BattleStatus.FINISHED);
            assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).as("BATTLE_FINISHED behind a BATTLE_OVER")
                    .hasSize(1);
        }
    }

    /** 대결 제출(BattleService#submit). 받으면 "submitted"와 제출 번호, 거절되면 REFUSED와 에러 코드를 돌려준다. */
    private String submitOrRefusal(Player player, long battleId, String code) {
        try {
            return "submitted " + battleService.submit(player.id(), battleId, code).id();
        } catch (ApiException e) {
            return REFUSED + e.getErrorCode();
        }
    }

    /** 낙관적 락의 기권이 시도를 다 쓰면 409(BATTLE_BUSY)로 답한다. 대결은 그대로이고, 다시 누르면 끝난다. */
    @Test
    void anOptimisticForfeitThatRunsOutOfAttemptsAnswersBusy() throws Exception {
        finishers.use(new OptimisticFinisher(repository, notifier, battleClock, properties, stats, 1));
        Round r = race.newRound();
        String guestCode = FakeWorker.uniqueCode("guest-submits");
        race.holdJudging(guestCode);
        HeldTransaction guestSubmit = race.openSubmit(r.guest(), r.battleId(), guestCode, true);

        Future<String> forfeit = race.inBackground(race.forfeit(r.host(), r.battleId()).action());
        race.awaitWaitingForTheBattleRow(r.battleId(), guestSubmit.connectionId());
        guestSubmit.commit();
        guestSubmit.await();

        assertThat(forfeit.get(ROUND_TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo(REFUSED + ErrorCode.BATTLE_BUSY);
        assertThat(repository.find(r.battleId()).orElseThrow().status()).isEqualTo(BattleStatus.IN_PROGRESS);
        assertThat(messages.toBattle(r.battleId(), "BATTLE_FINISHED")).isEmpty();

        battleService.forfeit(r.host().id(), r.battleId());
        assertThat(repository.find(r.battleId()).orElseThrow())
                .extracting(Battle::status, Battle::finishReason, Battle::winnerUserId)
                .containsExactly(BattleStatus.FINISHED, FinishReason.FORFEIT, r.guest().id());
    }

    /**
     * 조건부 UPDATE의 기권이 잡기에서 0행이면, 그사이 다른 트랜잭션이 상태를 바꾼 것이다. 다시 읽고 지금 상태로 답한다
     * (BATTLE_OVER). 테스트가 대결 행을 잠그고 끝낸 채(커밋 전) 기다리는 동안, 기권은 진행 중인 대결을 읽고 잡으려다 기다린다.
     */
    @Test
    void aConditionalForfeitWhoseClaimFindsTheBattleFinishedReReadsAndRefuses() throws Exception {
        finishers.use(FinishStrategy.CONDITIONAL);
        Round r = race.newRound();
        AtomicLong holderConnection = new AtomicLong();
        CountDownLatch finished = new CountDownLatch(1);
        CountDownLatch commit = race.hold();
        Future<?> holder = race.inBackground(() -> {
            race.readCommitted().executeWithoutResult(status -> {
                holderConnection.set(race.connectionId());
                repository.lock(r.battleId()).orElseThrow();
                assertThat(repository.finish(r.battleId(), null, FinishReason.TIME_UP, battleClock.now())).isOne();
                finished.countDown();
                FinishRace.awaitLatch(commit);
            });
            return null;
        });
        assertThat(finished.await(BattleClient.TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        FinishStats.Snapshot before = stats.snapshot();

        Future<String> forfeit = race.inBackground(race.forfeit(r.host(), r.battleId()).action());
        race.awaitWaitingForTheBattleRow(r.battleId(), holderConnection.get());
        commit.countDown();
        holder.get(BattleClient.TIMEOUT.toSeconds(), TimeUnit.SECONDS);

        assertThat(forfeit.get(BattleClient.TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo(REFUSED + ErrorCode.BATTLE_OVER);
        assertThat(stats.snapshot().minus(before).conditionalZeroRowClaims()).isPositive();
        assertThat(repository.find(r.battleId()).orElseThrow().finishReason()).isEqualTo(FinishReason.TIME_UP);
    }

    /** 기권 하나만 한 판의 기록. 받아들여진 기권은 응답에서 읽는다(FinishRace#observe). */
    private static Race forfeitOnly(String forfeitResponse, FinishedBy finishedBy) {
        return forfeitsOnly(List.of(forfeitResponse), finishedBy);
    }

    /** 기권만 한 판의 기록. 기권의 응답을 한 순서대로 받는다. */
    private static Race forfeitsOnly(List<String> forfeitResponses, FinishedBy finishedBy) {
        return new Race(forfeitResponses.stream().map(response -> new Timed(Kind.FORFEIT, response, 0, 0)).toList(), 0,
                Counters.NONE, finishedBy);
    }
}
