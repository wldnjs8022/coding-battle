package com.codingbattle.api.battle;

import static com.codingbattle.api.battle.BattleClient.TIMEOUT;
import static com.codingbattle.api.battle.BattleClient.list;
import static com.codingbattle.api.battle.BattleClient.map;
import static com.codingbattle.api.battle.BattleClient.mySubmission;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codingbattle.api.BattleMessages;
import com.codingbattle.api.FakeAiHintClient;
import com.codingbattle.api.FakeWorker;
import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.TestClock;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.battle.BattleClient.Player;
import com.codingbattle.api.problem.ProblemSyncService;
import com.codingbattle.api.user.UserService;
import com.codingbattle.common.judge.Verdict;
import com.codingbattle.common.problem.ProblemLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.FileSystemUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * 대결 한 판이 점수를 매기고 끝나는 과정을 진짜 파이프라인으로 확인한다. 제출은 아웃박스와 RabbitMQ를 거쳐 FakeWorker가
 * 채점하고, 결과는 JudgeResultService와 대결의 심판(BattleReferee)이 반영한다. 시간은 TestClock으로 돌리고, 1초마다 도는
 * 스케줄러도 진짜다.
 *
 * <p>FakeWorker는 결과를 정해 둘 수 있고(willFinish), 채점을 붙잡아 결과가 늦게 오게 할 수 있다(holdBeforeDone). 그래서
 * "먼저 낸 제출의 결과가 나중에 온다" 같은 순서를 마음대로 만든다. 시각은 모두 대결 시작 시각에서 흐른 초로 적는다.
 *
 * <p>결과를 반영하며 성적을 적고 끝내는 길(채점 결과, 힌트를 연 뒤의 확인)이 끝내기 방법(app.battle.finish-strategy)마다 다르므로,
 * 그 길을 지나는 테스트는 세 방법 모두로 돌린다. 1초마다 도는 스케줄러를 몇 초씩 지켜보는 테스트는 기본값(비관적 락)으로만
 * 돌린다. 스케줄러가 하는 확인은 BattleFinishRaceTest가 방법마다 천 번 넘게 부른다.
 */
@IntegrationTest
class BattleFlowTest {

    private static final String SLUG = "sum-two";
    private static final Path FIXTURE = Path.of(IntegrationTest.PROBLEMS_FIXTURE_DIR);

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    UserService userService;

    @Autowired
    JwtTokenService jwtTokenService;

    @Autowired
    TestClock clock;

    @Autowired
    FakeWorker fakeWorker;

    @Autowired
    BattleMessages messages;

    @Autowired
    ProblemSyncService problemSyncService;

    @Autowired
    BattleFinishers finishers;

    private BattleClient client;
    private Player host;
    private Player guest;

    /** 이 테스트가 붙잡아 둔 채점. 테스트가 중간에 실패해도 @AfterEach가 모두 풀어 준다. */
    private final List<CountDownLatch> holds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        client = new BattleClient(mockMvc, jsonMapper, userService, jwtTokenService, clock);
        host = client.newPlayer("host");
        guest = client.newPlayer("guest");
    }

    @AfterEach
    void releaseHeldJudging() {
        holds.forEach(CountDownLatch::countDown);
        finishers.useConfigured();
    }

    @ParameterizedTest
    @EnumSource(FinishStrategy.class)
    void anEarlierWrongAnswerJudgedAfterALaterAcceptedOneStillCountsAndTheLowerScoreWins(FinishStrategy strategy) throws Exception {
        finishers.use(strategy);
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);

        // 10초: host의 1번은 WA인데 채점이 늦게 끝난다.
        at(battleId, 10);
        String slowWrong = FakeWorker.uniqueCode("slow-wrong");
        fakeWorker.willFinish(slowWrong, Verdict.WA, "03", 7, null);
        CountDownLatch releaseWrong = holdBeforeDone(slowWrong);
        client.submitOk(host, battleId, slowWrong);
        // 20초: host의 2번은 AC이고 먼저 채점된다.
        at(battleId, 20);
        long accepted = client.submitOk(host, battleId, FakeWorker.uniqueCode("fast-right"));
        Map<String, Object> view = client.awaitJudged(host, battleId, accepted);

        // 1번이 아직 채점 중이라 1번이 정답일 수도 있다. 2번은 채점됐지만 아직 맞힌 것으로 치지 않는다.
        assertThat(view).containsEntry("status", "IN_PROGRESS");
        assertThat(map(view, "me")).containsEntry("solved", false).containsEntry("wrongCount", 0);

        // 1번이 WA로 나오면 1번은 틀린 수에, 2번은 점수에 들어간다. 20초 + 틀림 300초 = 320.
        releaseWrong.countDown();
        view = client.awaitView(host, battleId, v -> Boolean.TRUE.equals(map(v, "me").get("solved")));
        assertThat(map(view, "me"))
                .containsEntry("wrongCount", 1)
                .containsEntry("scoreSeconds", 320)
                .containsEntry("solvedAt", mySubmission(view, accepted).orElseThrow().get("submittedAt"));
        // guest는 지금 맞히면 20초라 아직 이길 수 있으므로 대결은 이어진다.
        assertThat(view).containsEntry("status", "IN_PROGRESS");

        // 30초: guest가 맞힌다. 늦게 맞혔지만 점수(30)가 낮아 이긴다. 둘 다 맞혔으므로 스케줄러를 기다리지 않고 끝난다.
        at(battleId, 30);
        client.submitOk(guest, battleId, FakeWorker.uniqueCode("guest-right"));
        Map<String, Object> finished = client.awaitStatus(host, battleId, "FINISHED");

        assertThat(map(finished, "result"))
                .containsEntry("winnerUserId", (int) guest.id())
                .containsEntry("finishReason", "BOTH_SOLVED");
        assertThat(map(finished, "opponent")).containsEntry("scoreSeconds", 30);
        assertFinishedByTheResult(battleId);
        assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).singleElement().satisfies(message -> {
            assertThat(message).containsEntry("status", "FINISHED")
                    .containsEntry("winnerUserId", (int) guest.id())
                    .containsEntry("finishReason", "BOTH_SOLVED");
            assertThat(list(message, "participants"))
                    .extracting(participant -> participant.get("userId"), participant -> participant.get("scoreSeconds"))
                    .containsExactly(
                            tuple((int) host.id(), 320),
                            tuple((int) guest.id(), 30));
        });
    }

    @ParameterizedTest
    @EnumSource(FinishStrategy.class)
    void anEarlierAcceptedAnswerJudgedLateCountsAndEndsTheBattleOnceTheOpponentCannotWin(FinishStrategy strategy) throws Exception {
        finishers.use(strategy);
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);

        at(battleId, 10);
        String slowRight = FakeWorker.uniqueCode("slow-right");
        CountDownLatch release = holdBeforeDone(slowRight);
        long first = client.submitOk(host, battleId, slowRight);
        at(battleId, 20);
        long second = client.submitOk(host, battleId, FakeWorker.uniqueCode("fast-right"));
        client.awaitJudged(host, battleId, second);
        assertThat(client.viewOk(host, battleId)).containsEntry("status", "IN_PROGRESS");

        // 10초에 낸 1번이 정답으로 나오면 그것이 점수에 들어간다(점수 10). guest는 지금(20초) 맞혀도 20이라 이길 수 없고
        // 채점 중인 제출도 없다. 결과를 반영하면서 바로 끝낸다.
        release.countDown();
        Map<String, Object> finished = client.awaitStatus(host, battleId, "FINISHED");

        assertThat(map(finished, "result"))
                .containsEntry("winnerUserId", (int) host.id())
                .containsEntry("finishReason", "OPPONENT_CANNOT_WIN");
        assertThat(map(finished, "me"))
                .containsEntry("scoreSeconds", 10)
                .containsEntry("solvedAt", mySubmission(finished, first).orElseThrow().get("submittedAt"));
        assertFinishedByTheResult(battleId);
    }

    @Test
    void theSchedulerEndsTheBattleWhenTimeLeavesTheOpponentNoChance() throws Exception {
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 10);
        solveWithOneWrongAnswer(host, battleId); // 10초 + 300초 = 310

        // 309초: guest가 지금 맞히면 309라 아직 이길 수 있다. 스케줄러가 여러 번 돌아도 끝나지 않는다.
        at(battleId, 309);
        await().during(Duration.ofMillis(1500)).atMost(TIMEOUT)
                .until(() -> "IN_PROGRESS".equals(client.viewOk(host, battleId).get("status")));

        // 310초: 이제 guest가 맞혀도 310이라 같은 점수, 먼저 맞힌 host가 이긴다. 아무 요청 없이 스케줄러가 끝낸다.
        at(battleId, 310);
        Map<String, Object> finished = client.awaitStatus(host, battleId, "FINISHED");

        assertThat(map(finished, "result"))
                .containsEntry("winnerUserId", (int) host.id())
                .containsEntry("finishReason", "OPPONENT_CANNOT_WIN");
        assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).hasSize(1);
    }

    @Test
    void aPendingSubmissionOfTheOpponentKeepsTheBattleGoing() throws Exception {
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 10);
        solveWithOneWrongAnswer(host, battleId); // 310
        String pending = FakeWorker.uniqueCode("guest-pending");
        fakeWorker.willFinish(pending, Verdict.CE, null, null, "컴파일 에러");
        CountDownLatch release = holdBeforeJudging(pending);
        client.submitOk(guest, battleId, pending);

        // 400초: 점수로는 guest가 이미 질 것 같지만, 채점 중인 제출이 정답일 수 있으니 결과를 기다린다.
        at(battleId, 400);
        await().during(Duration.ofSeconds(2)).atMost(TIMEOUT)
                .until(() -> "IN_PROGRESS".equals(client.viewOk(host, battleId).get("status")));

        // CE(벌점 없음)로 나오면 더 기다릴 것이 없다. 결과를 반영하면서 바로 끝낸다.
        release.countDown();
        Map<String, Object> finished = client.awaitStatus(host, battleId, "FINISHED");
        assertThat(map(finished, "result"))
                .containsEntry("winnerUserId", (int) host.id())
                .containsEntry("finishReason", "OPPONENT_CANNOT_WIN");
        assertThat(map(finished, "opponent")).containsEntry("wrongCount", 0).containsEntry("solved", false);
        assertFinishedByTheResult(battleId);
    }

    @ParameterizedTest
    @EnumSource(FinishStrategy.class)
    void hintsCountOnlyIfOpenedBeforeTheAcceptedSubmissionAndCanEndTheBattle(FinishStrategy strategy) throws Exception {
        finishers.use(strategy);
        List<String> hints = new ProblemLoader().load(FIXTURE.resolve(SLUG)).hints();
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);

        // 10초: 1단계 힌트를 연다(벌점 180초). 본문은 연 사람만 받고, 토픽에는 "몇 단계를 열었다"만 간다.
        at(battleId, 10);
        assertThat(client.hintOk(host, battleId))
                .isEqualTo(Map.of("level", 1, "text", hints.get(0), "penaltySeconds", 180, "ai", false));
        assertThat(messages.toBattle(battleId, "HINT_USED")).containsExactly(Map.of(
                "type", "HINT_USED", "battleId", (int) battleId, "userId", (int) host.id(), "level", 1));

        // 20초: 정답을 낸다. 25초: 채점을 기다리는 동안 2단계 힌트를 연다. 아직 맞힌 것이 아니라서 열 수는 있다.
        at(battleId, 20);
        String right = FakeWorker.uniqueCode("right-then-hint");
        CountDownLatch release = holdBeforeDone(right);
        client.submitOk(host, battleId, right);
        at(battleId, 25);
        assertThat(client.hintOk(host, battleId)).containsEntry("level", 2).containsEntry("penaltySeconds", 420);

        // 정답은 20초에 냈으므로 25초에 연 2단계 힌트는 점수에 들지 않는다. 20 + 180 = 200.
        release.countDown();
        Map<String, Object> view = client.awaitView(host, battleId, v -> Boolean.TRUE.equals(map(v, "me").get("solved")));
        assertThat(map(view, "me")).containsEntry("scoreSeconds", 200).containsEntry("hintsUsed", 2);
        assertThat(list(view, "myHints")).containsExactly(
                Map.of("level", 1, "text", hints.get(0), "penaltySeconds", 180, "ai", false),
                Map.of("level", 2, "text", hints.get(1), "penaltySeconds", 420, "ai", false));
        // 상대에게는 연 힌트 수와 점수만 보이고 힌트 본문은 보이지 않는다.
        Map<String, Object> guestView = client.viewOk(guest, battleId);
        assertThat(map(guestView, "opponent")).containsEntry("hintsUsed", 2).containsEntry("scoreSeconds", 200);
        assertThat(list(guestView, "myHints")).isEmpty();

        // 25초에 guest가 1단계 힌트를 열면, guest가 지금 맞혀도 25 + 180 = 205로 200을 넘는다. 힌트를 연 요청이 그 자리에서
        // 조기 종료를 확인하므로 스케줄러를 기다리지 않고 끝난다. 힌트는 그대로 준다.
        assertThat(client.hintOk(guest, battleId)).containsEntry("level", 1);
        Map<String, Object> finished = client.viewOk(guest, battleId);
        assertThat(finished).containsEntry("status", "FINISHED");
        assertThat(map(finished, "result"))
                .containsEntry("winnerUserId", (int) host.id())
                .containsEntry("finishReason", "OPPONENT_CANNOT_WIN");
    }

    @Test
    void thereAreOnlyTwoHints() throws Exception {
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);

        client.hintOk(guest, battleId);
        client.hintOk(guest, battleId);

        expectNoMoreHints(guest, battleId);
        assertThat(map(client.viewOk(host, battleId), "opponent")).containsEntry("hintsUsed", 2);
    }

    /**
     * 힌트가 둘보다 적은 문제도 있다(hints.md는 없어도 되고, "## " 제목이 하나뿐이어도 된다). 대결은 그 문제에 있는 만큼만
     * 열게 하고, 화면에도 그 수(rules.hintCount)를 알린다. 5단계의 AI 힌트는 그 문제의 글 힌트를 모두 연 뒤에 받는다. 글 힌트가
     * 없는 문제면 바로 받는다. 단계는 늘 3이다. 테스트용 문제를 임시 폴더에 복사해 sum-two의 힌트를 하나로 줄이고
     * max-number의 hints.md를 지운 뒤 DB에 맞춘다. 다른 테스트도 같은 DB를 쓰므로 끝나면 원래 테스트용 문제로 되돌린다.
     */
    @Test
    void aProblemWithFewerHintsOffersOnlyThose(@TempDir Path tempDir) throws Exception {
        Path problems = tempDir.resolve("problems");
        FileSystemUtils.copyRecursively(FIXTURE, problems);
        Path sumTwoHints = problems.resolve("sum-two/hints.md");
        String twoHints = Files.readString(sumTwoHints);
        Files.writeString(sumTwoHints, twoHints.substring(0, twoHints.indexOf("## 2단계")));
        Files.delete(problems.resolve("max-number/hints.md"));
        List<String> oneHint = new ProblemLoader().load(problems.resolve("sum-two")).hints();
        assertThat(oneHint).hasSize(1); // 줄인 파일에 정말 힌트가 하나만 남았는지
        try {
            problemSyncService.sync(problems);

            // 힌트가 하나인 문제: 1단계만 열린다.
            long battleId = client.startAndSkipCountdown(host, guest, "sum-two");
            assertThat(map(client.viewOk(host, battleId), "rules")).containsEntry("hintCount", 1);
            assertThat(client.hintOk(host, battleId))
                    .isEqualTo(Map.of("level", 1, "text", oneHint.getFirst(), "penaltySeconds", 180, "ai", false));
            expectNoMoreHints(host, battleId);
            assertThat(map(client.viewOk(host, battleId), "me")).containsEntry("hintsUsed", 1);
            // 글 힌트를 모두(하나) 열었으니 AI 힌트를 받는다.
            assertThat(client.aiHintOk(host, battleId, FakeAiHintClient.uniqueCode("one-written-hint")))
                    .containsEntry("level", 3).containsEntry("ai", true);
            assertThat(map(client.viewOk(host, battleId), "me")).containsEntry("hintsUsed", 2).containsEntry("aiHintUsed", true);

            // 힌트가 없는 문제: 하나도 열리지 않는다.
            Player third = client.newPlayer("nohint");
            Player fourth = client.newPlayer("nohint");
            long noHints = client.startAndSkipCountdown(third, fourth, "max-number");
            assertThat(map(client.viewOk(third, noHints), "rules")).containsEntry("hintCount", 0);
            expectNoMoreHints(third, noHints);
            assertThat(map(client.viewOk(third, noHints), "me")).containsEntry("hintsUsed", 0);
            assertThat(messages.toBattle(noHints, "HINT_USED")).isEmpty();
            // 글 힌트가 없으니 AI 힌트는 바로 받는다.
            assertThat(client.aiHintOk(third, noHints, FakeAiHintClient.uniqueCode("no-written-hints")))
                    .containsEntry("level", 3);
            assertThat(map(client.viewOk(third, noHints), "me")).containsEntry("hintsUsed", 1).containsEntry("aiHintUsed", true);
        } finally {
            problemSyncService.sync(FIXTURE);
        }
    }

    @ParameterizedTest
    @EnumSource(FinishStrategy.class)
    void timeUpWaitsForThePendingResultAndThenFinishes(FinishStrategy strategy) throws Exception {
        finishers.use(strategy);
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);

        // 29분 59초: guest가 정답을 낸다. 채점은 시간이 끝난 뒤에 끝난다.
        at(battleId, 1799);
        String lastMinute = FakeWorker.uniqueCode("last-second");
        CountDownLatch release = holdBeforeDone(lastMinute);
        long submissionId = client.submitOk(guest, battleId, lastMinute);

        // 30분: 시간이 끝났지만 채점 중인 제출이 있어 FINISHING으로 기다린다. 이제 제출, 힌트, 기권은 받지 않는다. 시작한
        // 대결이라 나가기(방 닫기)도 안 된다.
        at(battleId, 1800);
        client.awaitStatus(host, battleId, "FINISHING");
        client.submit(host, battleId, FakeWorker.uniqueCode("too-late")).andExpect(jsonPath("$.code").value("BATTLE_OVER"));
        client.hint(host, battleId).andExpect(jsonPath("$.code").value("BATTLE_OVER"));
        client.forfeit(host, battleId).andExpect(jsonPath("$.code").value("BATTLE_OVER"));
        client.leave(host, battleId).andExpect(jsonPath("$.code").value("BATTLE_ALREADY_STARTED"));

        // 결과가 오면 FINISHED. 정답은 시간 안에(1799초) 냈으므로 guest가 이긴다. 결과를 반영하면서 바로 끝낸다.
        release.countDown();
        Map<String, Object> finished = client.awaitStatus(guest, battleId, "FINISHED");
        assertThat(map(finished, "result"))
                .containsEntry("winnerUserId", (int) guest.id())
                .containsEntry("finishReason", "TIME_UP");
        assertThat(map(finished, "me"))
                .containsEntry("scoreSeconds", 1799)
                .containsEntry("solvedAt", mySubmission(finished, submissionId).orElseThrow().get("submittedAt"));
        assertFinishedByTheResult(battleId);
    }

    @Test
    void timeUpWithoutASolverIsADraw() throws Exception {
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        String wrong = FakeWorker.uniqueCode("never-right");
        fakeWorker.willFinish(wrong, Verdict.TLE, "05", 1000, null);
        client.awaitJudged(host, battleId, client.submitOk(host, battleId, wrong));

        at(battleId, 1800);
        Map<String, Object> finished = client.awaitStatus(host, battleId, "FINISHED");

        assertThat(map(finished, "result"))
                .containsEntry("winnerUserId", null)
                .containsEntry("finishReason", "TIME_UP");
        assertThat(map(finished, "me")).containsEntry("wrongCount", 1).containsEntry("solved", false);
    }

    @Test
    void eachResultGoesToItsOwnerAndTheOpponentSeesOnlyTheVerdict() throws Exception {
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 3);
        String code = FakeWorker.uniqueCode("owner-only");
        fakeWorker.willFinish(code, Verdict.WA, "02", 15, "2번 테스트의 출력이 달라요.");

        long submissionId = client.submitOk(host, battleId, code);

        // 낸 사람에게만: 실패한 테스트, 실행 시간, 설명까지.
        await().atMost(TIMEOUT).until(() -> !messages.toUser(host.id()).isEmpty());
        assertThat(messages.toUser(host.id())).singleElement().satisfies(message -> assertThat(message)
                .containsOnlyKeys("type", "battleId", "submissionId", "status", "verdict", "failedCase", "timeMs", "message")
                .containsEntry("type", "SUBMISSION_RESULT")
                .containsEntry("battleId", (int) battleId)
                .containsEntry("submissionId", (int) submissionId)
                .containsEntry("status", "DONE")
                .containsEntry("verdict", "WA")
                .containsEntry("failedCase", "02")
                .containsEntry("timeMs", 15)
                .containsEntry("message", "2번 테스트의 출력이 달라요."));
        assertThat(messages.toUser(guest.id())).isEmpty();
        // 토픽에는 저장될 때(PENDING) 한 번, 채점이 끝났을 때(DONE) 한 번. 판정만 있다. DONE은 SUBMISSION_RESULT 바로 뒤에
        // 같은 스레드에서 나가므로 잠깐 기다린다.
        await().atMost(TIMEOUT).until(() -> messages.toBattle(battleId, "OPPONENT_SUBMITTED").size() == 2);
        assertThat(messages.toBattle(battleId, "OPPONENT_SUBMITTED"))
                .extracting(message -> message.get("status"), message -> message.get("verdict"))
                .containsExactly(
                        tuple("PENDING", null),
                        tuple("DONE", "WA"));
        assertThat(messages.toBattle(battleId, "OPPONENT_SUBMITTED")).allSatisfy(message -> assertThat(message)
                .doesNotContainKeys("failedCase", "timeMs", "message", "code"));

        // 화면도 같다. 내 제출에는 실패한 테스트와 실행 시간이 있고, 상대의 제출에는 판정만 있다.
        assertThat(list(client.viewOk(host, battleId), "mySubmissions")).singleElement().satisfies(submission -> assertThat(submission)
                .containsOnlyKeys("id", "submittedAt", "status", "verdict", "failedCase", "timeMs")
                .containsEntry("verdict", "WA")
                .containsEntry("failedCase", "02")
                .containsEntry("timeMs", 15));
        assertThat(list(client.viewOk(guest, battleId), "opponentSubmissions")).singleElement().satisfies(submission ->
                assertThat(submission).containsOnlyKeys("id", "submittedAt", "status", "verdict").containsEntry("verdict", "WA"));
    }

    @ParameterizedTest
    @EnumSource(FinishStrategy.class)
    void aResultArrivingAfterTheBattleEndedIsReportedButChangesNothing(FinishStrategy strategy) throws Exception {
        finishers.use(strategy);
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 5);
        String right = FakeWorker.uniqueCode("right-after-forfeit");
        CountDownLatch release = holdBeforeDone(right);
        long submissionId = client.submitOk(host, battleId, right);
        client.forfeitOk(guest, battleId); // host가 이긴다

        release.countDown();
        await().atMost(TIMEOUT).until(() -> !messages.toUser(host.id()).isEmpty());

        // 결과는 낸 사람에게 알리고 제출 목록에도 보이지만, 끝난 대결의 성적과 승자는 그대로다. 종료 소식도 한 번뿐이다.
        Map<String, Object> view = client.awaitJudged(host, battleId, submissionId);
        assertThat(map(view, "me")).containsEntry("solved", false).containsEntry("scoreSeconds", null);
        assertThat(map(view, "result"))
                .containsEntry("winnerUserId", (int) host.id())
                .containsEntry("finishReason", "FORFEIT");
        assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).hasSize(1);
    }

    /**
     * 종료 소식(BATTLE_FINISHED)이 한 번 나갔고, 1초마다 도는 스케줄러가 아니라 채점 결과를 반영한 쪽이 보냈는지 본다.
     * 이 테스트들의 "결과를 반영하면서 바로 끝낸다"를 확인하는 것이다. 화면을 기다리는 것만으로는 확인되지 않는다. 결과를
     * 반영하는 쪽이 끝내지 않아도 1초 안에 스케줄러가 같은 이유로 끝내기 때문이다. 결과(DONE)와 끝내기는 한 트랜잭션에서
     * 함께 커밋되므로 스케줄러는 그 결과를 커밋 전에 볼 수 없다. 그래서 어느 끝내기 방법이든 스케줄러가 먼저 끝내는 일은 없다.
     */
    private void assertFinishedByTheResult(long battleId) {
        // 상태는 커밋되자마자 GET으로 보이지만 소식은 커밋된 뒤에 나가므로 잠깐 기다린다.
        await().atMost(TIMEOUT).until(() -> !messages.sendersToBattle(battleId, "BATTLE_FINISHED").isEmpty());
        assertThat(messages.sendersToBattle(battleId, "BATTLE_FINISHED"))
                .singleElement(InstanceOfAssertFactories.STRING)
                .doesNotStartWith(BattleMessages.SCHEDULER_THREAD_PREFIX);
    }

    private void expectNoMoreHints(Player player, long battleId) throws Exception {
        client.hint(player, battleId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NO_MORE_HINTS"))
                .andExpect(jsonPath("$.detail").value("더 열 힌트가 없어요."));
    }

    /** 시계를 대결 시작 시각에서 seconds초 뒤로 돌린다. */
    private void at(long battleId, int seconds) throws Exception {
        Instant startsAt = Instant.parse((String) client.viewOk(host, battleId).get("startsAt"));
        clock.advanceTo(startsAt.plusSeconds(seconds));
    }

    /** player가 지금 시각에 WA 하나, AC 하나를 차례로 내고 둘 다 채점되기를 기다린다. 점수는 지금까지 흐른 초 + 300이다. */
    private void solveWithOneWrongAnswer(Player player, long battleId) throws Exception {
        String wrong = FakeWorker.uniqueCode("wrong");
        fakeWorker.willFinish(wrong, Verdict.WA, "01", 2, null);
        client.awaitJudged(player, battleId, client.submitOk(player, battleId, wrong));
        long accepted = client.submitOk(player, battleId, FakeWorker.uniqueCode("right"));
        Map<String, Object> view = client.awaitJudged(player, battleId, accepted);
        assertThat(map(view, "me")).containsEntry("solved", true).containsEntry("wrongCount", 1);
        assertThat(view).containsEntry("status", "IN_PROGRESS");
    }

    private CountDownLatch holdBeforeDone(String code) {
        CountDownLatch latch = new CountDownLatch(1);
        holds.add(latch);
        fakeWorker.holdBeforeDone(code, latch);
        return latch;
    }

    private CountDownLatch holdBeforeJudging(String code) {
        CountDownLatch latch = new CountDownLatch(1);
        holds.add(latch);
        fakeWorker.holdBeforeJudging(code, latch);
        return latch;
    }
}
