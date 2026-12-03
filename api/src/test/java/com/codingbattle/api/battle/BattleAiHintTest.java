package com.codingbattle.api.battle;

import static com.codingbattle.api.battle.BattleClient.TIMEOUT;
import static com.codingbattle.api.battle.BattleClient.idOf;
import static com.codingbattle.api.battle.BattleClient.list;
import static com.codingbattle.api.battle.BattleClient.map;
import static com.codingbattle.api.battle.BattleClient.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anthropic.client.AnthropicClient;
import com.codingbattle.api.BattleMessages;
import com.codingbattle.api.FakeAiHintClient;
import com.codingbattle.api.FakeWorker;
import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.TestClock;
import com.codingbattle.api.aihint.AiHintClient;
import com.codingbattle.api.aihint.AiHintFailedException;
import com.codingbattle.api.aihint.AiHintQuestion;
import com.codingbattle.api.aihint.ClaudeAiHintClient;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.battle.BattleClient.Player;
import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import com.codingbattle.api.user.UserService;
import com.codingbattle.common.judge.Verdict;
import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.ProblemLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * 5단계의 AI 힌트(POST /api/battles/{id}/ai-hint). Claude 대신 {@link FakeAiHintClient}가 답한다. 가짜는 답을 정해 두거나,
 * 생각하는 것처럼 답을 붙잡아 두거나(holdUntil), 실패하게 할 수 있다. 그래서 "AI가 생각하는 사이에" 일어나는 일을 마음대로
 * 만든다. 시각은 모두 대결 시작 시각에서 흐른 초로 적는다.
 *
 * <p>가장 중요한 약속은 AI를 기다리는 동안 대결 행의 잠금도, DB 커넥션도 쥐지 않는다는 것이다. 그동안 같은 대결의 다른 쓰기
 * (상대의 제출과 힌트, 1초마다 도는 확인, 기권)가 가짜가 붙잡힌 시간보다 훨씬 짧은 시간 안에 끝나는지 본다. 또 어느 길로 끝나든
 * 받는 중 표시가 지워지는지, 아무것도 적지 않은 실패에는 벌점이 없는지 본다.
 */
@IntegrationTest
class BattleAiHintTest {

    private static final String SLUG = "sum-two";
    private static final Path FIXTURE = Path.of(IntegrationTest.PROBLEMS_FIXTURE_DIR);

    /** AI가 붙잡혀 있는 동안 다른 쓰기가 끝나야 하는 시간. 가짜는 30초까지 붙잡혀 있을 수 있다. */
    private static final Duration PROMPTLY = Duration.ofSeconds(3);

    /** 이 문제의 정답 풀이(solution/Main.java)에만 있는 줄. AI에게 가는 질문 어디에도 없어야 한다. */
    private static final String SOLUTION_LINE = "System.out.println(a + b);";

    /**
     * 상대가 받은 컴파일 에러의 설명. javac의 설명은 상대의 코드 줄을 옮겨 적는다. 내 AI 힌트의 질문에 들어가면 상대의 코드가
     * AI에게 가므로 어디에도 없어야 한다.
     */
    private static final String GUEST_COMPILE_ERROR =
            "Main.java:7: error: cannot find symbol\n        guestOnlySecret(a, b);\n        ^";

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
    FakeAiHintClient fakeAi;

    @Autowired
    BattleMessages messages;

    @Autowired
    BattleFinishers finishers;

    @Autowired
    BattleTicker ticker;

    @Autowired
    BattleReferee referee;

    @Autowired
    AiHintFeature aiHints;

    @Autowired
    AiHintService aiHintService;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    ApplicationContext context;

    private final ExecutorService executor = Executors.newCachedThreadPool();

    /** 이 테스트가 붙잡아 둔 AI와 채점. 테스트가 중간에 실패해도 @AfterEach가 모두 풀어 준다. */
    private final List<CountDownLatch> holds = new ArrayList<>();

    private BattleClient client;
    private Player host;
    private Player guest;
    /** 문제 폴더의 그 문제. AI에게 간 본문과 글 힌트를 이것과 견준다. */
    private ProblemDefinition problem;
    private List<String> writtenHints;

    @BeforeEach
    void setUp() {
        client = new BattleClient(mockMvc, jsonMapper, userService, jwtTokenService, clock);
        host = client.newPlayer("host");
        guest = client.newPlayer("guest");
        problem = new ProblemLoader().load(FIXTURE.resolve(SLUG));
        writtenHints = problem.hints();
    }

    @AfterEach
    void cleanUp() throws InterruptedException {
        holds.forEach(CountDownLatch::countDown);
        aiHints.useConfigured();
        finishers.useConfigured();
        ticker.resume();
        executor.shutdownNow();
        assertThat(executor.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
    }

    /**
     * 빌드는 Anthropic을 부르지 않는다. 테스트의 컨텍스트에 있는 AI 클라이언트는 가짜 하나뿐이고, Claude 클라이언트와
     * Anthropic SDK의 클라이언트는 아예 없다(app.ai-hint.enabled=false, IntegrationTest).
     */
    @Test
    void theTestsNeverTalkToAnthropic() {
        assertThat(context.getBeansOfType(AiHintClient.class)).containsOnlyKeys("fakeAiHintClient");
        assertThat(context.getBeanNamesForType(ClaudeAiHintClient.class)).isEmpty();
        assertThat(context.getBeanNamesForType(AnthropicClient.class)).isEmpty();
        assertThat(aiHints.enabled()).isTrue();
    }

    /**
     * 한 판의 흐름. 글 힌트 두 개를 연 뒤 AI 힌트를 요청하고, AI가 생각하는 사이 시계가 흐른다. 연 시각은 답을 받아 적은
     * 때(35초)이고, 벌점은 그때 생긴다. 상대에게는 HINT_USED(3단계)가 한 번 가고 글은 가지 않는다. 받는 중 표시를 적을 때는
     * version을 올리지 않고, 힌트를 적을 때 한 번 올린다. 두 번째 요청은 NO_MORE_HINTS다.
     *
     * <p>AI에게 간 질문도 본다. 문제 본문은 문제 폴더의 것 그대로이고(정답 풀이가 붙지 않았다), 마지막 채점 결과는 요청한 사람의
     * 것뿐이다. 상대는 먼저 컴파일 에러를 받았지만 그 결과와 설명(상대의 코드를 옮겨 적는다)은 질문에 없다.
     */
    @Test
    void theAiHintIsRecordedWhenItArrivesAndOnlyOnce() throws Exception {
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 5);
        String guestCode = FakeWorker.uniqueCode("guest-compile-error");
        fakeWorker.willFinish(guestCode, Verdict.CE, null, null, GUEST_COMPILE_ERROR);
        client.awaitJudged(guest, battleId, client.submitOk(guest, battleId, guestCode));
        at(battleId, 10);
        client.hintOk(host, battleId);
        client.hintOk(host, battleId);
        long versionBefore = version(battleId);

        // 20초: AI 힌트를 요청한다. AI는 답을 붙잡고 있다.
        at(battleId, 20);
        String code = FakeAiHintClient.uniqueCode("happy");
        fakeAi.willAnswer(code, "덧셈 결과를 담는 변수의 자료형을 보세요. 입력이 크면 넘칠 수 있어요.");
        CountDownLatch release = hold();
        Future<MvcResult> pending = requestHeld(host, battleId, code, release);

        // 받는 중: 표시를 적고 커밋했다. version은 그대로다. 새로고침한 화면은 기다리는 중이라고 보여 줄 수 있다.
        Instant requestedAt = startsAt(battleId).plusSeconds(20);
        assertThat(aiRow(battleId, host)).isEqualTo(new AiRow(requestedAt, null, null));
        assertThat(version(battleId)).isEqualTo(versionBefore);
        Map<String, Object> waiting = client.viewOk(host, battleId);
        assertThat(Instant.parse((String) waiting.get("aiHintRequestedAt"))).isEqualTo(requestedAt);
        assertThat(map(waiting, "rules")).containsEntry("aiHintEnabled", true).containsEntry("aiHintPenaltySeconds", 600);
        assertThat(map(waiting, "me")).containsEntry("hintsUsed", 2).containsEntry("aiHintUsed", false);
        // 상대는 내가 AI 힌트를 기다리는지 모른다.
        assertThat(client.viewOk(guest, battleId)).containsEntry("aiHintRequestedAt", null);

        // 35초: 답이 온다.
        at(battleId, 35);
        release.countDown();
        MvcResult result = pending.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        Map<String, Object> hint = read(result);
        assertThat(hint).isEqualTo(Map.of("level", 3, "text", "덧셈 결과를 담는 변수의 자료형을 보세요. 입력이 크면 넘칠 수 있어요.",
                "penaltySeconds", 600, "ai", true));

        // 연 시각은 답을 받아 적은 때다. 표시는 지웠고 version은 한 번 올랐다.
        assertThat(aiRow(battleId, host)).isEqualTo(
                new AiRow(null, startsAt(battleId).plusSeconds(35), "덧셈 결과를 담는 변수의 자료형을 보세요. 입력이 크면 넘칠 수 있어요."));
        assertThat(version(battleId)).isEqualTo(versionBefore + 1);
        assertThat(messages.toBattle(battleId, "HINT_USED"))
                .extracting(message -> message.get("level"))
                .containsExactly(1, 2, 3);
        assertThat(messages.toBattle(battleId, "HINT_USED").getLast())
                .isEqualTo(Map.of("type", "HINT_USED", "battleId", (int) battleId, "userId", (int) host.id(), "level", 3));

        // 화면: 내 힌트 셋(AI 힌트는 맨 뒤), 연 힌트 수 3. 상대는 수만 보고 글은 못 본다.
        Map<String, Object> view = client.viewOk(host, battleId);
        assertThat(list(view, "myHints")).containsExactly(
                Map.of("level", 1, "text", writtenHints.get(0), "penaltySeconds", 180, "ai", false),
                Map.of("level", 2, "text", writtenHints.get(1), "penaltySeconds", 420, "ai", false),
                hint);
        assertThat(map(view, "me")).containsEntry("hintsUsed", 3).containsEntry("aiHintUsed", true);
        assertThat(view).containsEntry("aiHintRequestedAt", null);
        Map<String, Object> guestView = client.viewOk(guest, battleId);
        assertThat(map(guestView, "opponent")).containsEntry("hintsUsed", 3).containsEntry("aiHintUsed", true);
        assertThat(list(guestView, "myHints")).isEmpty();
        assertThat(jsonMapper.writeValueAsString(guestView)).doesNotContain("덧셈 결과를 담는");

        // AI는 문제 본문(문제 폴더의 것 그대로), 글 힌트 둘, 지금 코드를 받았다. 정답 풀이는 질문 어디에도 없다. 내 채점된 제출은
        // 아직 없다. 상대의 컴파일 에러는 상대의 것이라 마지막 채점 결과로 가지 않았다. 부른 스레드에는 트랜잭션도 커넥션도 없었다.
        assertThat(Files.readString(FIXTURE.resolve(SLUG).resolve("solution/Main.java"))).contains(SOLUTION_LINE);
        assertThat(fakeAi.calls(code)).singleElement().satisfies(call -> {
            assertThat(call.question().statementMd()).isEqualTo(problem.statementMd());
            assertThat(call.question().writtenHints()).isEqualTo(writtenHints);
            assertThat(call.question().lastResult()).as("the requester has no judged submission").isNull();
            assertThat(call.question().toString()).doesNotContain(SOLUTION_LINE).doesNotContain("guestOnlySecret");
            assertThat(call.inTransaction()).isFalse();
            assertThat(call.holdsResources()).isFalse();
        });

        // 한 대결에 AI 힌트는 한 번이다. 글 힌트도 더 없다.
        expectError(client.aiHint(host, battleId, FakeAiHintClient.uniqueCode("again")), 409, "NO_MORE_HINTS", "더 열 힌트가 없어요.");
        expectError(client.hint(host, battleId), 409, "NO_MORE_HINTS", "더 열 힌트가 없어요.");

        // 50초에 맞히면 점수는 50 + 180 + 420 + 600이다. AI 힌트는 정답을 내기 전에 받았으니 벌점이 든다.
        at(battleId, 50);
        long accepted = client.submitOk(host, battleId, FakeWorker.uniqueCode("right-after-ai"));
        client.awaitJudged(host, battleId, accepted);
        assertThat(map(client.viewOk(host, battleId), "me")).containsEntry("scoreSeconds", 50 + 180 + 420 + 600);
    }

    /**
     * 요청은 정답을 내기 전(10초)에 했지만 답은 정답을 낸 뒤(30초)에 왔다. 연 시각은 답을 받은 때라서 벌점에 들지 않는다. 그
     * 정답에 도움이 될 수 없었기 때문이다. 내 마지막 채점 결과(WA, 3번)는 AI에게 넘어갔다. 상대가 그 뒤에 받은 결과(WA, 5번)는
     * 대결 안에서 가장 최근 것이지만 상대의 것이라 넘어가지 않았다.
     */
    @Test
    void anAiHintThatArrivesAfterTheAcceptedSubmissionCostsNothing() throws Exception {
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 5);
        String wrong = FakeWorker.uniqueCode("wrong-first");
        fakeWorker.willFinish(wrong, Verdict.WA, "03", 4, null);
        client.awaitJudged(host, battleId, client.submitOk(host, battleId, wrong)); // 틀림 +300
        client.hintOk(host, battleId);
        client.hintOk(host, battleId);
        at(battleId, 7);
        String guestWrong = FakeWorker.uniqueCode("guest-wrong-later");
        fakeWorker.willFinish(guestWrong, Verdict.WA, "05", 2, null);
        client.awaitJudged(guest, battleId, client.submitOk(guest, battleId, guestWrong));

        at(battleId, 10);
        String code = FakeAiHintClient.uniqueCode("late-answer");
        CountDownLatch releaseAi = hold();
        Future<MvcResult> pending = requestHeld(host, battleId, code, releaseAi);

        // 20초: AI를 기다리는 사이 정답을 낸다. 채점은 AI의 답을 적은 뒤에 끝나게 붙잡는다.
        at(battleId, 20);
        String right = FakeWorker.uniqueCode("right-while-waiting");
        CountDownLatch releaseJudging = hold();
        fakeWorker.holdBeforeDone(right, releaseJudging);
        long accepted = client.submitOk(host, battleId, right);

        // 30초: AI의 답이 온다. 아직 맞힌 것이 아니라서(채점 중) 적는다.
        at(battleId, 30);
        releaseAi.countDown();
        assertThat(pending.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
        assertThat(aiRow(battleId, host).openedAt()).isEqualTo(startsAt(battleId).plusSeconds(30));

        // 정답이 채점되면 점수는 20 + 300 + 180 + 420이다. 30초에 받은 AI 힌트(600)는 들지 않는다.
        releaseJudging.countDown();
        Map<String, Object> view = client.awaitView(host, battleId, v -> Boolean.TRUE.equals(map(v, "me").get("solved")));
        assertThat(map(view, "me")).containsEntry("scoreSeconds", 20 + 300 + 180 + 420).containsEntry("hintsUsed", 3);
        assertThat(BattleClient.mySubmission(view, accepted)).isPresent();
        assertThat(fakeAi.calls(code)).singleElement().satisfies(call ->
                assertThat(call.question().lastResult()).isEqualTo(new AiHintQuestion.LastResult(Verdict.WA, "03", null)));
    }

    /**
     * 받을 수 있는 때가 아니면 대결 행을 잠근 뒤 이 순서로 거절한다. 참가자가 아니면 404, 꺼져 있으면 AI_HINT_DISABLED, 제출과
     * 같은 때가 아니면(시작 전, 카운트다운, 끝남, 맞힘) 그 에러, 글 힌트를 다 열지 않았으면 AI_HINT_NOT_YET. 어느 것도 AI를
     * 부르지 않고 아무것도 적지 않는다.
     */
    @Test
    void anAiHintIsRefusedUntilItCanBeGiven() throws Exception {
        Map<String, Object> created = client.createOk(host, SLUG);
        long battleId = idOf(created);
        String code = FakeAiHintClient.uniqueCode("refused");

        // 방에서 기다리는 중. 참가자가 아니면 404가 먼저다.
        expectError(client.aiHint(client.newPlayer("stranger"), battleId, code), 404, "BATTLE_NOT_FOUND", "대결을 찾을 수 없어요.");
        expectError(client.aiHint(host, battleId, code), 409, "BATTLE_NOT_STARTED", "아직 대결이 시작되지 않았어요.");

        // 카운트다운 중
        client.joinOk(guest, (String) created.get("inviteCode"));
        client.readyOk(host, battleId);
        client.readyOk(guest, battleId);
        expectError(client.aiHint(host, battleId, code), 409, "BATTLE_NOT_STARTED", "아직 대결이 시작되지 않았어요.");

        // 시작한 뒤에도 글 힌트를 모두 열어야 한다.
        at(battleId, 1);
        expectError(client.aiHint(host, battleId, code), 409, "AI_HINT_NOT_YET", "앞 단계 힌트를 모두 먼저 열어야 해요.");
        client.hintOk(host, battleId);
        expectError(client.aiHint(host, battleId, code), 409, "AI_HINT_NOT_YET", "앞 단계 힌트를 모두 먼저 열어야 해요.");
        client.hintOk(host, battleId);

        // 꺼져 있으면 무엇보다 먼저(참가자인지 다음으로) 거절한다. 화면도 버튼을 숨기도록 알린다.
        aiHints.turnOff();
        expectError(client.aiHint(host, battleId, code), 409, "AI_HINT_DISABLED", "AI 힌트를 쓸 수 없어요.");
        expectError(client.aiHint(guest, battleId, code), 409, "AI_HINT_DISABLED", "AI 힌트를 쓸 수 없어요.");
        assertThat(map(client.viewOk(host, battleId), "rules")).containsEntry("aiHintEnabled", false);
        aiHints.useConfigured();

        // 맞힌 사람은 받지 않는다. host는 1초에 맞혀 1 + 180 + 420 = 601점이고, guest는 지금 맞히면 1점이라 대결은 이어진다.
        String right = FakeWorker.uniqueCode("solved-before-ai");
        client.awaitJudged(host, battleId, client.submitOk(host, battleId, right));
        expectError(client.aiHint(host, battleId, code), 409, "ALREADY_SOLVED", "이미 맞혔어요.");

        // 종료 시각부터는 받지 않는다(스케줄러가 이미 끝냈을 수도 있다. 어느 쪽이든 BATTLE_OVER다).
        at(battleId, 1800);
        expectError(client.aiHint(guest, battleId, code), 409, "BATTLE_OVER", "대결이 끝났어요.");

        assertThat(fakeAi.calls(code)).isEmpty();
        assertThat(aiRow(battleId, host)).isEqualTo(new AiRow(null, null, null));
        assertThat(aiRow(battleId, guest)).isEqualTo(new AiRow(null, null, null));
        assertThat(messages.toBattle(battleId, "HINT_USED")).extracting(message -> message.get("level")).doesNotContain(3);
    }

    /**
     * AI가 생각하는 동안(가짜가 답을 붙잡고 있는 동안) 같은 대결의 다른 쓰기가 곧바로 끝난다. 요청은 대결 행의 잠금도 DB 커넥션도
     * 쥐고 있지 않다. 상대의 제출과 글 힌트, 1초마다 도는 확인, 화면 조회, 마지막으로 상대의 기권. 대결이 끝났으니 AI의 답은
     * 적지 않고 409(BATTLE_OVER)로 답한다. 벌점도 없고 받는 중 표시도 지워진다. 끝내기 방법마다 본다(기권이 그 길을 지난다).
     */
    @ParameterizedTest
    @EnumSource(FinishStrategy.class)
    void nothingWaitsForTheAiAndAForfeitMeanwhileWins(FinishStrategy strategy) throws Exception {
        finishers.use(strategy);
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 10);
        client.hintOk(host, battleId);
        client.hintOk(host, battleId);
        String code = FakeAiHintClient.uniqueCode("no-lock");
        CountDownLatch release = hold();
        Future<MvcResult> pending = requestHeld(host, battleId, code, release);

        at(battleId, 15);
        String guestCode = FakeWorker.uniqueCode("guest-while-ai-thinks");
        fakeWorker.willFinish(guestCode, Verdict.WA, "02", 3, null);
        long guestSubmission = promptly(() -> client.submitOk(guest, battleId, guestCode));
        promptly(() -> client.hintOk(guest, battleId));
        promptly(() -> {
            referee.checkInNewTransaction(battleId);
            return null;
        });
        Map<String, Object> hostView = promptly(() -> client.viewOk(host, battleId));
        assertThat(hostView.get("aiHintRequestedAt")).isNotNull();
        client.awaitJudged(guest, battleId, guestSubmission);
        Map<String, Object> forfeited = promptly(() -> client.forfeitOk(guest, battleId));
        assertThat(map(forfeited, "result")).containsEntry("finishReason", "FORFEIT").containsEntry("winnerUserId", (int) host.id());

        // AI를 부른 스레드에는 트랜잭션도, 묶인 커넥션도 없었다.
        assertThat(fakeAi.calls(code)).singleElement().satisfies(call -> {
            assertThat(call.inTransaction()).isFalse();
            assertThat(call.holdsResources()).isFalse();
        });

        release.countDown();
        expectError(pending.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS), 409, "BATTLE_OVER", "대결이 끝났어요.");
        assertNothingRecorded(battleId, host);
        assertThat(map(client.viewOk(host, battleId), "result")).containsEntry("finishReason", "FORFEIT");
    }

    /** AI가 생각하는 사이 시간이 다 되어 1초마다 도는 확인이 대결을 끝냈다. 답은 적지 않는다. */
    @Test
    void timeRunsOutWhileTheAiThinks() throws Exception {
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 1700);
        client.hintOk(host, battleId);
        client.hintOk(host, battleId);
        String code = FakeAiHintClient.uniqueCode("time-up");
        CountDownLatch release = hold();
        Future<MvcResult> pending = requestHeld(host, battleId, code, release);

        at(battleId, 1800);
        Map<String, Object> finished = client.awaitStatus(host, battleId, "FINISHED");
        assertThat(map(finished, "result")).containsEntry("finishReason", "TIME_UP");

        release.countDown();
        expectError(pending.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS), 409, "BATTLE_OVER", "대결이 끝났어요.");
        assertNothingRecorded(battleId, host);
    }

    /** AI가 생각하는 사이 앞서 낸 정답이 채점됐다. 맞힌 사람에게는 적지 않는다(벌점도 없다). */
    @Test
    void solvingWhileTheAiThinksMakesTheAnswerUseless() throws Exception {
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 10);
        client.hintOk(host, battleId);
        client.hintOk(host, battleId);
        String right = FakeWorker.uniqueCode("right-before-ai");
        CountDownLatch releaseJudging = hold();
        fakeWorker.holdBeforeDone(right, releaseJudging);
        long accepted = client.submitOk(host, battleId, right);
        String code = FakeAiHintClient.uniqueCode("solved-meanwhile");
        CountDownLatch releaseAi = hold();
        Future<MvcResult> pending = requestHeld(host, battleId, code, releaseAi);

        releaseJudging.countDown();
        client.awaitView(host, battleId, v -> Boolean.TRUE.equals(map(v, "me").get("solved")));
        releaseAi.countDown();

        expectError(pending.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS), 409, "ALREADY_SOLVED", "이미 맞혔어요.");
        assertNothingRecorded(battleId, host);
        assertThat(map(client.viewOk(host, battleId), "me")).containsEntry("scoreSeconds", 10 + 180 + 420);
        assertThat(BattleClient.mySubmission(client.viewOk(host, battleId), accepted)).isPresent();
    }

    /**
     * 같은 사람이 같은 순간에 다섯 번 눌러도 AI는 한 번만 부른다. 요청을 적는 트랜잭션이 대결 행의 잠금으로 줄을 서서, 처음 적은
     * 요청 뒤의 넷은 받는 중 표시를 보고 AI_HINT_PENDING으로 끝난다.
     */
    @Test
    void manyRequestsAtOnceMakeOneAiCall() throws Exception {
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 10);
        client.hintOk(host, battleId);
        client.hintOk(host, battleId);
        String code = FakeAiHintClient.uniqueCode("burst");
        CountDownLatch release = hold();
        fakeAi.holdUntil(code, release);

        CyclicBarrier barrier = new CyclicBarrier(5);
        List<Future<Object>> requests = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            requests.add(executor.submit(() -> {
                barrier.await();
                try {
                    return aiHintService.request(host.id(), battleId, code);
                } catch (ApiException e) {
                    return e.getErrorCode();
                }
            }));
        }
        await().atMost(TIMEOUT).until(() -> requests.stream().filter(Future::isDone).count() == 4);
        assertThat(fakeAi.calls(code)).hasSize(1);
        release.countDown();

        List<Object> outcomes = new ArrayList<>();
        for (Future<Object> request : requests) {
            outcomes.add(request.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS));
        }
        assertThat(outcomes).filteredOn(ErrorCode.AI_HINT_PENDING::equals).hasSize(4);
        assertThat(outcomes).filteredOn(BattleHint.class::isInstance).singleElement()
                .isEqualTo(new BattleHint(3, FakeAiHintClient.DEFAULT_ANSWER, 600, true));
        assertThat(fakeAi.calls(code)).hasSize(1);
        assertThat(messages.toBattle(battleId, "HINT_USED")).filteredOn(message -> message.get("level").equals(3)).hasSize(1);
    }

    /**
     * 받는 중에 다시 누르면 AI_HINT_PENDING이다(HTTP로 본다). AI가 실패하면(시간 초과 등) 503(AI_HINT_FAILED)이고 아무것도 적지
     * 않으며 표시를 지운다. 코드뿐인 답, 클라이언트의 예상하지 못한 예외, 라이브러리 버전이 맞지 않아 나는 에러
     * (NoClassDefFoundError)도 같다. 그 에러도 500이 아니라 503이다. 그 뒤 다시 누르면 받는다.
     */
    @Test
    void aFailedAiCallChargesNothingAndCanBeRetried() throws Exception {
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 10);
        client.hintOk(host, battleId);
        client.hintOk(host, battleId);

        String slow = FakeAiHintClient.uniqueCode("slow-then-timeout");
        fakeAi.willFail(slow, AiHintFailedException.Reason.TIMEOUT);
        CountDownLatch release = hold();
        Future<MvcResult> pending = requestHeld(host, battleId, slow, release);
        expectError(client.aiHint(host, battleId, FakeAiHintClient.uniqueCode("pressed-again")),
                409, "AI_HINT_PENDING", "AI 힌트를 받고 있어요. 잠시 기다려 주세요.");
        release.countDown();
        expectError(pending.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS),
                503, "AI_HINT_FAILED", "AI 힌트를 받지 못했어요. 벌점은 매기지 않았어요. 다시 시도해 주세요.");
        assertNothingRecorded(battleId, host);

        String codeOnly = FakeAiHintClient.uniqueCode("code-only");
        fakeAi.willAnswer(codeOnly, "```java\nlong sum = (long) a + b;\n```");
        expectError(client.aiHint(host, battleId, codeOnly), 503, "AI_HINT_FAILED",
                "AI 힌트를 받지 못했어요. 벌점은 매기지 않았어요. 다시 시도해 주세요.");
        assertNothingRecorded(battleId, host);

        String broken = FakeAiHintClient.uniqueCode("client-bug");
        fakeAi.willThrow(broken, new IllegalStateException("a bug in the AI client"));
        expectError(client.aiHint(host, battleId, broken), 503, "AI_HINT_FAILED",
                "AI 힌트를 받지 못했어요. 벌점은 매기지 않았어요. 다시 시도해 주세요.");
        assertNothingRecorded(battleId, host);

        String linkage = FakeAiHintClient.uniqueCode("linkage-error");
        fakeAi.willThrow(linkage, new NoClassDefFoundError("com/fasterxml/jackson/module/kotlin/KotlinModule"));
        expectError(client.aiHint(host, battleId, linkage), 503, "AI_HINT_FAILED",
                "AI 힌트를 받지 못했어요. 벌점은 매기지 않았어요. 다시 시도해 주세요.");
        assertNothingRecorded(battleId, host);

        // 다시 누르면 받는다. 코드 블록은 지우고 글만 적는다.
        String retry = FakeAiHintClient.uniqueCode("retry");
        fakeAi.willAnswer(retry, "덧셈 결과의 범위를 보세요.\n```java\nlong sum = a + b;\n```\n자료형이 답이에요.");
        Map<String, Object> hint = client.aiHintOk(host, battleId, retry);
        assertThat(hint).containsEntry("text", "덧셈 결과의 범위를 보세요.\n\n자료형이 답이에요.").containsEntry("level", 3);
        assertThat(aiRow(battleId, host).text()).isEqualTo("덧셈 결과의 범위를 보세요.\n\n자료형이 답이에요.");
        assertThat(messages.toBattle(battleId, "HINT_USED")).filteredOn(message -> message.get("level").equals(3)).hasSize(1);
    }

    /**
     * AI를 기다리던 api가 죽으면 받는 중 표시가 남는다. 표시가 AI 제한 시간 + 30초(테스트 설정으로 90초)보다 오래되면 다음 요청이
     * 덮어쓴다. 그 전에는 AI_HINT_PENDING이다. 덮어쓰인 요청의 답이 뒤늦게 와도 적지 않는다.
     */
    @Test
    void aRequestThatNeverFinishedIsReplacedAfterTheTimeoutAndThirtySeconds() throws Exception {
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 10);
        client.hintOk(host, battleId);
        client.hintOk(host, battleId);

        // 죽은 api가 남긴 표시(89초 전): 아직 버려진 것이 아니다.
        Instant now = clock.instant();
        setRequestedAt(battleId, host, now.minusSeconds(89));
        expectError(client.aiHint(host, battleId, FakeAiHintClient.uniqueCode("too-early")),
                409, "AI_HINT_PENDING", "AI 힌트를 받고 있어요. 잠시 기다려 주세요.");
        // 90초가 지난 표시는 덮어쓴다. 화면도 더는 기다리는 중으로 보여 주지 않는다.
        setRequestedAt(battleId, host, now.minusSeconds(90));
        assertThat(client.viewOk(host, battleId)).containsEntry("aiHintRequestedAt", null);

        // 이번에는 살아 있는 요청이 너무 오래 걸린다(가짜가 붙잡고 있다). 90초 뒤 다음 요청이 자리를 가져가 먼저 받는다.
        String slow = FakeAiHintClient.uniqueCode("too-slow");
        CountDownLatch release = hold();
        Future<MvcResult> pending = requestHeld(host, battleId, slow, release);
        clock.advance(Duration.ofSeconds(89));
        expectError(client.aiHint(host, battleId, FakeAiHintClient.uniqueCode("still-early")),
                409, "AI_HINT_PENDING", "AI 힌트를 받고 있어요. 잠시 기다려 주세요.");
        clock.advance(Duration.ofSeconds(1));
        String fast = FakeAiHintClient.uniqueCode("replaces");
        fakeAi.willAnswer(fast, "새 요청의 힌트예요.");
        assertThat(client.aiHintOk(host, battleId, fast)).containsEntry("text", "새 요청의 힌트예요.");

        // 늦게 온 첫 요청의 답은 적지 않는다(이미 AI 힌트를 받았다).
        release.countDown();
        expectError(pending.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS), 409, "NO_MORE_HINTS", "더 열 힌트가 없어요.");
        assertThat(aiRow(battleId, host).text()).isEqualTo("새 요청의 힌트예요.");
        assertThat(aiRow(battleId, host).requestedAt()).isNull();
    }

    /**
     * 버려진 것으로 보인 요청(A)이 늦게 끝나도, 그 자리를 가져간 요청(B)이 아직 답을 기다리고 있으면 B의 받는 중 표시는 지우지
     * 않는다. A가 실패하든(실패를 적는 트랜잭션) 답을 받든(답을 적는 트랜잭션) A는 아무것도 적지 않고 503(AI_HINT_FAILED)이며,
     * 두 트랜잭션 모두 표시가 A의 것일 때만 지운다. B의 표시를 지우면 B가 기다리는 사이 다시 누른 요청이 AI를 또 부르고(값을 두 번
     * 치른다) B의 답은 적지 못한 채 버려진다. B가 먼저 적었을 때는 위의 테스트다(A는 409 NO_MORE_HINTS).
     */
    @ParameterizedTest(name = "the replaced request {0}")
    @ValueSource(strings = {"fails", "answers"})
    void aReplacedRequestThatEndsLateLeavesTheNewMarkAlone(String ending) throws Exception {
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 10);
        client.hintOk(host, battleId);
        client.hintOk(host, battleId);

        // A는 10초에 시작해 붙잡혀 있다. 90초가 지나 버려진 것으로 보이자 B가 100초에 표시를 덮어쓰고 AI를 기다린다.
        String first = FakeAiHintClient.uniqueCode("replaced-then-" + ending);
        if (ending.equals("fails")) {
            fakeAi.willFail(first, AiHintFailedException.Reason.NETWORK);
        } else {
            fakeAi.willAnswer(first, "버려진 요청의 힌트예요.");
        }
        CountDownLatch releaseFirst = hold();
        Future<MvcResult> pendingFirst = requestHeld(host, battleId, first, releaseFirst);
        clock.advance(Duration.ofSeconds(90));
        String second = FakeAiHintClient.uniqueCode("replacing");
        fakeAi.willAnswer(second, "자리를 가져간 요청의 힌트예요.");
        CountDownLatch releaseSecond = hold();
        Future<MvcResult> pendingSecond = requestHeld(host, battleId, second, releaseSecond);
        Instant secondMark = startsAt(battleId).plusSeconds(100);
        assertThat(aiRow(battleId, host)).isEqualTo(new AiRow(secondMark, null, null));

        // A가 늦게 끝난다. 아무것도 적지 않고 503이며, B의 표시는 그대로다.
        releaseFirst.countDown();
        expectError(pendingFirst.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS),
                503, "AI_HINT_FAILED", "AI 힌트를 받지 못했어요. 벌점은 매기지 않았어요. 다시 시도해 주세요.");
        assertThat(aiRow(battleId, host)).as("the mark of the request that replaced it")
                .isEqualTo(new AiRow(secondMark, null, null));

        // 1초 뒤, B가 기다리는 동안 다시 누르면 AI를 부르지 않고 AI_HINT_PENDING이다.
        clock.advance(Duration.ofSeconds(1));
        String again = FakeAiHintClient.uniqueCode("pressed-while-replacing-waits");
        expectError(client.aiHint(host, battleId, again), 409, "AI_HINT_PENDING", "AI 힌트를 받고 있어요. 잠시 기다려 주세요.");
        assertThat(fakeAi.calls(again)).isEmpty();

        // B의 답은 받은 때(101초)로 적는다. A의 글은 어디에도 없다.
        releaseSecond.countDown();
        assertThat(pendingSecond.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
        assertThat(aiRow(battleId, host))
                .isEqualTo(new AiRow(null, startsAt(battleId).plusSeconds(101), "자리를 가져간 요청의 힌트예요."));
        assertThat(messages.toBattle(battleId, "HINT_USED")).filteredOn(message -> message.get("level").equals(3)).hasSize(1);
    }

    /**
     * AI 힌트의 벌점도 글 힌트처럼 조기 종료(OPPONENT_CANNOT_WIN)를 바로 맞출 수 있다. 상대는 40초에 틀린 셋을 안고 맞혀
     * 940점이다. 나는 글 힌트 둘(600)을 열어 40초에는 640이라 아직 이길 수 있었다. 50초에 AI 힌트(600)를 받으면 지금 맞혀도
     * 1250이라 이길 수 없다. 힌트를 적은 요청이 그 자리에서 끝내고(스케줄러를 기다리지 않는다), 힌트는 그대로 준다.
     */
    @ParameterizedTest
    @EnumSource(FinishStrategy.class)
    void theAiHintPenaltyCanEndTheBattleRightAway(FinishStrategy strategy) throws Exception {
        finishers.use(strategy);
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        at(battleId, 5);
        client.hintOk(host, battleId);
        client.hintOk(host, battleId);
        for (int i = 0; i < 3; i++) {
            String wrong = FakeWorker.uniqueCode("guest-wrong-" + i);
            fakeWorker.willFinish(wrong, Verdict.WA, "01", 2, null);
            client.awaitJudged(guest, battleId, client.submitOk(guest, battleId, wrong));
        }
        at(battleId, 40);
        client.awaitJudged(guest, battleId, client.submitOk(guest, battleId, FakeWorker.uniqueCode("guest-right")));
        Map<String, Object> before = client.viewOk(host, battleId);
        assertThat(before).containsEntry("status", "IN_PROGRESS");
        assertThat(map(before, "opponent")).containsEntry("scoreSeconds", 940);

        at(battleId, 50);
        assertThat(client.aiHintOk(host, battleId, FakeAiHintClient.uniqueCode("game-over")))
                .containsEntry("level", 3).containsEntry("ai", true);

        Map<String, Object> finished = client.viewOk(host, battleId);
        assertThat(finished).containsEntry("status", "FINISHED");
        assertThat(map(finished, "result"))
                .containsEntry("winnerUserId", (int) guest.id())
                .containsEntry("finishReason", "OPPONENT_CANNOT_WIN");
        await().atMost(TIMEOUT).until(() -> !messages.sendersToBattle(battleId, "BATTLE_FINISHED").isEmpty());
        assertThat(messages.sendersToBattle(battleId, "BATTLE_FINISHED"))
                .singleElement(InstanceOfAssertFactories.STRING)
                .doesNotStartWith(BattleMessages.SCHEDULER_THREAD_PREFIX);
    }

    /**
     * HTTP의 약속. 토큰이 있어야 하고, 본문의 code는 빠지면 400, 64KB를 넘으면 400, 1MiB를 넘으면 413이다. 빈 코드는 받는다
     * (아직 아무것도 쓰지 않았다면 AI가 무엇부터 할지 알려 준다). 에러는 모두 같은 problem+json 모양이다.
     */
    @Test
    void theEndpointNeedsATokenAndChecksTheBody() throws Exception {
        mockMvc.perform(post("/api/battles/1/ai-hint").contentType(MediaType.APPLICATION_JSON).content("{\"code\": \"\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        expectError(mockMvc.perform(post("/api/battles/abc/ai-hint")
                        .header(HttpHeaders.AUTHORIZATION, host.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\": \"\"}")),
                404, "BATTLE_NOT_FOUND", "대결을 찾을 수 없어요.");
        expectError(mockMvc.perform(post("/api/battles/{id}/ai-hint", battleId)
                        .header(HttpHeaders.AUTHORIZATION, host.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")),
                400, "INVALID_REQUEST", "코드를 함께 보내 주세요. 비어 있어도 돼요.");
        expectError(client.aiHint(host, battleId, "가".repeat(21_846)), 400, "INVALID_REQUEST", "코드는 64KB까지 보낼 수 있어요.");
        expectError(client.aiHint(host, battleId, "a".repeat(1024 * 1024)),
                413, "REQUEST_TOO_LARGE", "요청이 너무 커요. 코드는 64KB까지 제출할 수 있어요.");

        // 빈 코드도 받는다. 64KB 꼭 맞는 코드도 받는다.
        at(battleId, 3);
        client.hintOk(host, battleId);
        client.hintOk(host, battleId);
        assertThat(client.aiHintOk(host, battleId, "")).containsEntry("level", 3);
        assertThat(fakeAi.calls("")).isNotEmpty().last()
                .satisfies(call -> assertThat(call.question().userId()).isEqualTo(host.id()));
        client.hintOk(guest, battleId);
        client.hintOk(guest, battleId);
        String largest = "a".repeat(64 * 1024);
        assertThat(client.aiHintOk(guest, battleId, largest)).containsEntry("level", 3);
    }

    /** 이 사람의 AI 힌트 요청이 다른 스레드에서 돌게 하고, AI(가짜)가 그 요청을 받아 붙잡을 때까지 기다린다. */
    private Future<MvcResult> requestHeld(Player player, long battleId, String code, CountDownLatch release) {
        fakeAi.holdUntil(code, release);
        Future<MvcResult> pending = executor.submit(() -> client.aiHint(player, battleId, code).andReturn());
        await().atMost(TIMEOUT).until(() -> fakeAi.calls(code).size() == 1);
        return pending;
    }

    /** AI가 붙잡혀 있는 동안 한 일이 {@link #PROMPTLY} 안에 끝나는지 본다. 잠금이나 커넥션을 기다리면 붙잡힌 시간만큼 걸린다. */
    private <T> T promptly(Callable<T> work) throws Exception {
        return executor.submit(work).get(PROMPTLY.toMillis(), TimeUnit.MILLISECONDS);
    }

    private CountDownLatch hold() {
        CountDownLatch latch = new CountDownLatch(1);
        holds.add(latch);
        return latch;
    }

    /** AI 힌트를 적지 않았고(벌점 없음), 받는 중 표시도 남지 않았고, 3단계 HINT_USED도 나가지 않았다. */
    private void assertNothingRecorded(long battleId, Player player) throws Exception {
        assertThat(aiRow(battleId, player)).isEqualTo(new AiRow(null, null, null));
        Map<String, Object> view = client.viewOk(player, battleId);
        assertThat(map(view, "me")).containsEntry("aiHintUsed", false).containsEntry("hintsUsed", 2);
        assertThat(view).containsEntry("aiHintRequestedAt", null);
        assertThat(list(view, "myHints")).extracting(hint -> hint.get("ai")).containsOnly(false);
        assertThat(messages.toBattle(battleId, "HINT_USED"))
                .filteredOn(message -> message.get("userId").equals((int) player.id()))
                .extracting(message -> message.get("level"))
                .doesNotContain(3);
    }

    private long version(long battleId) {
        return jdbcTemplate.queryForObject("SELECT version FROM battles WHERE id = ?", Long.class, battleId);
    }

    private AiRow aiRow(long battleId, Player player) {
        return jdbcTemplate.queryForObject("""
                        SELECT ai_hint_requested_at, ai_hint_opened_at, ai_hint_md
                        FROM battle_participants WHERE battle_id = ? AND user_id = ?""",
                (rs, rowNum) -> new AiRow(
                        instant(rs.getObject("ai_hint_requested_at", LocalDateTime.class)),
                        instant(rs.getObject("ai_hint_opened_at", LocalDateTime.class)),
                        rs.getString("ai_hint_md")),
                battleId, player.id());
    }

    /** 죽은 api가 남긴 것 같은 받는 중 표시를 바로 적는다. */
    private void setRequestedAt(long battleId, Player player, Instant requestedAt) {
        jdbcTemplate.update("UPDATE battle_participants SET ai_hint_requested_at = ? WHERE battle_id = ? AND user_id = ?",
                LocalDateTime.ofInstant(requestedAt, ZoneOffset.UTC), battleId, player.id());
    }

    private static @Nullable Instant instant(@Nullable LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private Instant startsAt(long battleId) throws Exception {
        return Instant.parse((String) client.viewOk(host, battleId).get("startsAt"));
    }

    /** 시계를 대결 시작 시각에서 seconds초 뒤로 돌린다. */
    private void at(long battleId, int seconds) throws Exception {
        clock.advanceTo(startsAt(battleId).plusSeconds(seconds));
    }

    private static void expectError(ResultActions result, int status, String code, String detail) throws Exception {
        expectError(result.andReturn(), status, code, detail);
    }

    private static void expectError(MvcResult result, int status, String code, String detail) throws Exception {
        status().is(status).match(result);
        content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON).match(result);
        jsonPath("$.status").value(status).match(result);
        jsonPath("$.code").value(code).match(result);
        jsonPath("$.detail").value(detail).match(result);
    }

    /** battle_participants의 AI 힌트 열 셋. */
    private record AiRow(@Nullable Instant requestedAt, @Nullable Instant openedAt, @Nullable String text) {
    }
}
