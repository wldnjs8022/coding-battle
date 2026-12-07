package com.codingbattle.api.practice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codingbattle.api.FakeWorker;
import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.TestClock;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.battle.BattleService;
import com.codingbattle.api.battle.BattleStatus;
import com.codingbattle.api.battle.BattleView;
import com.codingbattle.api.problem.Problem;
import com.codingbattle.api.problem.ProblemRepository;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserService;
import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.ProblemLoader;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * 연습 화면의 글 힌트(GET /api/problems/{slug}/hints/{level})의 계약. 응답 JSON, 에러 코드와 그 순서, 끝나지 않은 대결의
 * 참가자를 막는 잠금을 본다.
 *
 * <p>대결은 BattleService로 만들고 끝낸다(BattleConcurrencyTest처럼). 여기서 보는 것은 연습 힌트 API라서 대결 API의 JSON
 * 모양에는 기대지 않는다. 그것은 BattleApiTest가 본다.
 *
 * <p>테스트가 저장한 문제는 테스트가 끝날 때마다 지운다. 통합 테스트는 DB를 함께 쓰고, 문제 목록(ProblemApiTest)과 문제
 * 맞추기(ProblemSyncServiceTest)는 테스트용 문제 두 개(max-number, sum-two)만 있다고 본다. 대결은 테스트용 문제로만 만든다.
 * 테스트가 저장한 문제로 대결을 만들면 대결이 그 문제를 가리켜(외래 키) 지울 수 없다.
 */
@IntegrationTest
class PracticeHintApiTest {

    private static final String LOCKED_DETAIL = "대결에 참여하는 동안에는 연습 힌트를 볼 수 없어요. 대결이 끝나면 볼 수 있어요.";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final AtomicInteger PLAYER_SEQUENCE = new AtomicInteger();

    /** 테스트가 저장하는 문제의 힌트. 마크다운의 코드 블록, 줄바꿈, HTML에서 뜻이 있는 글자까지 그대로 오는지 본다. */
    private static final List<String> TWO_HINTS = List.of(
            "**정렬**부터 해 보세요.\n\n```java\nArrays.sort(a);\n```\n",
            "양 끝에서 좁혀 오세요. 합이 K보다 크면 오른쪽을, 작으면 왼쪽을 옮겨요(<, >, &도 그대로).\n");

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    UserService userService;

    @Autowired
    JwtTokenService jwtTokenService;

    @Autowired
    ProblemRepository problemRepository;

    @Autowired
    BattleService battleService;

    @Autowired
    TestClock clock;

    @Autowired
    FakeWorker fakeWorker;

    /** 이 테스트가 저장한 문제. @AfterEach가 지운다. */
    private final List<Problem> savedProblems = new ArrayList<>();

    /** 이 테스트가 붙잡아 둔 채점. 테스트가 중간에 실패해도 @AfterEach가 모두 풀어 준다. */
    private final List<CountDownLatch> holds = new ArrayList<>();

    /** 테스트용 문제 폴더의 sum-two/hints.md에 적힌 힌트. api가 뜰 때 DB로 옮긴 것과 같아야 한다. */
    private List<String> sumTwoHints;

    /** 대결에 들어가지 않는 사용자. */
    private Player reader;

    @BeforeEach
    void setUp() {
        sumTwoHints = new ProblemLoader().load(Path.of(IntegrationTest.PROBLEMS_FIXTURE_DIR, "sum-two")).hints();
        reader = newPlayer("reader");
    }

    @AfterEach
    void cleanUp() {
        holds.forEach(CountDownLatch::countDown);
        problemRepository.deleteAll(savedProblems);
    }

    @Test
    void needsAToken() throws Exception {
        mockMvc.perform(get("/api/problems/sum-two/hints/1"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.detail").value("로그인이 필요해요."))
                .andExpect(jsonPath("$.instance").value("/api/problems/sum-two/hints/1"));
    }

    @Test
    void opensEachLevelWithTheStoredText() throws Exception {
        saveProblem("practice-two-hints", TWO_HINTS);

        // 서버는 1단계를 먼저 열었는지 보지 않는다. 벌점이 없어서 막을 까닭이 없고, 차례대로 여는 것은 화면이 한다.
        expectHint(reader, "practice-two-hints", 2, TWO_HINTS.get(1));
        expectHint(reader, "practice-two-hints", 1, TWO_HINTS.get(0));
        // 아무것도 적지 않으므로 같은 단계를 다시 열어도 같은 답이다.
        expectHint(reader, "practice-two-hints", 1, TWO_HINTS.get(0));
    }

    /** api가 뜰 때 문제 폴더(hints.md)에서 DB로 옮겨 둔 힌트도 글자 그대로 나온다. */
    @Test
    void opensTheHintsOfASyncedProblem() throws Exception {
        assertThat(sumTwoHints).hasSize(2);

        expectHint(reader, "sum-two", 1, sumTwoHints.get(0));
        expectHint(reader, "sum-two", 2, sumTwoHints.get(1));
    }

    @Test
    void aLevelTheProblemDoesNotHaveIsNotFound() throws Exception {
        saveProblem("practice-two-hints", TWO_HINTS);
        saveProblem("practice-one-hint", List.of("하나뿐인 힌트\n"));
        saveProblem("practice-no-hints", List.of());

        expectHintNotFound(reader, "practice-two-hints", 0);
        expectHintNotFound(reader, "practice-two-hints", 3);
        expectHintNotFound(reader, "practice-two-hints", -1);
        expectHint(reader, "practice-one-hint", 1, "하나뿐인 힌트\n");
        expectHintNotFound(reader, "practice-one-hint", 2);
        expectHintNotFound(reader, "practice-no-hints", 1);
    }

    @Test
    void anUnknownProblemIsNotFound() throws Exception {
        expectError(hint(reader, "no-such-problem", 1), 404, "PROBLEM_NOT_FOUND", "문제를 찾을 수 없어요.")
                .andExpect(jsonPath("$.instance").value("/api/problems/no-such-problem/hints/1"));
        // 문제가 있는지는 단계보다 먼저 본다. 정수가 아닌 단계(400)는 그보다도 먼저다.
        expectError(hint(reader, "no-such-problem", 0), 404, "PROBLEM_NOT_FOUND", "문제를 찾을 수 없어요.");
        expectError(hint(reader, "no-such-problem", 3), 404, "PROBLEM_NOT_FOUND", "문제를 찾을 수 없어요.");
        expectError(hint(reader, "no-such-problem", "abc"), 400, "INVALID_REQUEST", "요청 형식이 올바르지 않아요.");
    }

    /**
     * 단계는 int로 받는다. 정수가 아니거나 int를 넘는 값은 컨트롤러에 오기 전에 Spring이 400으로 답하고, 본문은
     * GlobalExceptionHandler가 다른 400과 같은 모양으로 맞춘다. 그래서 문제나 잠금보다 먼저다.
     */
    @ParameterizedTest
    @ValueSource(strings = {"abc", "1.5", "2147483648"})
    void aLevelThatIsNotAnIntIsABadRequest(String level) throws Exception {
        expectError(hint(reader, "sum-two", level), 400, "INVALID_REQUEST", "요청 형식이 올바르지 않아요.")
                .andExpect(jsonPath("$.instance").value("/api/problems/sum-two/hints/" + level));
    }

    @Test
    void playersOfAWaitingRoomCannotOpenAnyPracticeHint() throws Exception {
        Player host = newPlayer("host");
        Player guest = newPlayer("guest");
        Player stranger = newPlayer("stranger");
        saveProblem("practice-two-hints", TWO_HINTS);
        expectHint(host, "sum-two", 1, sumTwoHints.get(0));

        BattleView room = battleService.create(host.id(), "sum-two");

        assertThat(room.status()).isEqualTo(BattleStatus.WAITING);
        // 에러 본문 전체. 다른 에러와 같은 모양에 그 대결의 번호(battleId)만 더해진다.
        Map<String, Object> locked = new LinkedHashMap<>();
        locked.put("type", "about:blank");
        locked.put("title", "Conflict");
        locked.put("status", 409);
        locked.put("detail", LOCKED_DETAIL);
        locked.put("instance", "/api/problems/sum-two/hints/1");
        locked.put("code", "PRACTICE_HINTS_LOCKED");
        locked.put("battleId", room.id());
        hint(host, "sum-two", 1)
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content().json(jsonMapper.writeValueAsString(locked), JsonCompareMode.STRICT));
        // 대결의 문제만이 아니라 어느 문제든 막는다. 그래야 어느 문제가 막혔는지로 방의 문제가 드러나지 않는다.
        expectLocked(host, "practice-two-hints", 1, room.id());
        expectLocked(host, "max-number", 2, room.id());
        // 잠금은 단계보다 먼저 본다. 문제가 있는지는 잠금보다 먼저 본다.
        expectLocked(host, "sum-two", 3, room.id());
        expectLocked(host, "sum-two", 0, room.id());
        expectError(hint(host, "no-such-problem", 1), 404, "PROBLEM_NOT_FOUND", "문제를 찾을 수 없어요.");
        // 정수가 아닌 단계(400)는 잠겨 있어도 무엇보다 먼저다.
        expectError(hint(host, "sum-two", "abc"), 400, "INVALID_REQUEST", "요청 형식이 올바르지 않아요.");

        // 들어온 사람도 막힌다. 그 대결에 없는 사람은 그대로 연다.
        battleService.join(guest.id(), room.inviteCode());
        expectLocked(guest, "sum-two", 2, room.id());
        expectHint(stranger, "sum-two", 1, sumTwoHints.get(0));

        // 시작하기 전에 나가면 방이 닫힌다(CANCELLED). 끝난 대결이라 두 사람 모두 다시 연다.
        assertThat(battleService.leave(guest.id(), room.id()).status()).isEqualTo(BattleStatus.CANCELLED);
        expectHint(host, "sum-two", 1, sumTwoHints.get(0));
        expectHint(guest, "practice-two-hints", 2, TWO_HINTS.get(1));
    }

    @Test
    void playersOfAStartedBattleCannotOpenPracticeHintsUntilItIsOver() throws Exception {
        Player host = newPlayer("host");
        Player guest = newPlayer("guest");
        Player stranger = newPlayer("stranger");
        long battleId = start(host, guest);

        // 둘 다 준비하면 IN_PROGRESS다. 시작 시각 전의 카운트다운도 그렇다.
        expectLocked(host, "sum-two", 1, battleId);
        expectLocked(guest, "max-number", 2, battleId);
        expectHint(stranger, "sum-two", 2, sumTwoHints.get(1));

        // 기권으로 끝나면(FINISHED) 두 사람 모두 다시 연다.
        assertThat(battleService.forfeit(host.id(), battleId).status()).isEqualTo(BattleStatus.FINISHED);
        expectHint(host, "sum-two", 1, sumTwoHints.get(0));
        expectHint(guest, "sum-two", 2, sumTwoHints.get(1));

        // 연습 힌트는 아무것도 적지 않는다. 끝난 대결의 참가자가 그 문제의 힌트를 열어도 그 대결의 힌트 기록은 그대로다.
        BattleView over = battleService.view(host.id(), battleId);
        assertThat(over.myHints()).isEmpty();
        assertThat(over.me().hintsUsed()).isZero();
        assertThat(Objects.requireNonNull(over.opponent()).hintsUsed()).isZero();
    }

    /** 시간은 끝났지만 채점 중인 제출을 기다리는 대결(FINISHING)도 끝나지 않은 대결이다. */
    @Test
    void playersOfABattleWaitingForAResultCannotOpenPracticeHints() throws Exception {
        Player host = newPlayer("host");
        Player guest = newPlayer("guest");
        long battleId = start(host, guest);
        BattleView started = battleService.view(host.id(), battleId);
        clock.advanceTo(Objects.requireNonNull(started.startsAt()));
        String pending = FakeWorker.uniqueCode("practice-hint-finishing");
        CountDownLatch release = new CountDownLatch(1);
        holds.add(release);
        fakeWorker.holdBeforeDone(pending, release);
        battleService.submit(host.id(), battleId, pending);
        clock.advanceTo(Objects.requireNonNull(started.endsAt()));
        awaitStatus(host, battleId, BattleStatus.FINISHING);

        expectLocked(host, "sum-two", 1, battleId);
        expectLocked(guest, "sum-two", 1, battleId);

        // 채점 결과가 오면 FINISHED가 되고 두 사람 모두 다시 연다.
        release.countDown();
        awaitStatus(host, battleId, BattleStatus.FINISHED);
        expectHint(host, "sum-two", 1, sumTwoHints.get(0));
        expectHint(guest, "sum-two", 1, sumTwoHints.get(0));
    }

    /** host가 sum-two로 방을 만들고 guest가 들어와 둘 다 준비한 대결의 id. 시계는 돌리지 않으므로 아직 카운트다운 중이다. */
    private long start(Player host, Player guest) {
        BattleView room = battleService.create(host.id(), "sum-two");
        battleService.join(guest.id(), room.inviteCode());
        battleService.ready(host.id(), room.id());
        assertThat(battleService.ready(guest.id(), room.id()).status()).isEqualTo(BattleStatus.IN_PROGRESS);
        return room.id();
    }

    /** 대결이 status가 될 때까지 기다린다(1초마다 도는 확인과 채점 결과는 따로 돈다). */
    private void awaitStatus(Player player, long battleId, BattleStatus status) {
        await().atMost(TIMEOUT).until(() -> battleService.view(player.id(), battleId).status(), status::equals);
    }

    private ResultActions hint(Player player, String slug, Object level) throws Exception {
        return mockMvc.perform(get("/api/problems/{slug}/hints/{level}", slug, level)
                .header(HttpHeaders.AUTHORIZATION, player.bearer()));
    }

    /** level단계 힌트가 저장된 글자 그대로 온다. 응답에는 level과 text 말고 아무것도 없다. */
    private void expectHint(Player player, String slug, int level, String text) throws Exception {
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("level", level);
        expected.put("text", text);
        hint(player, slug, level)
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json(jsonMapper.writeValueAsString(expected), JsonCompareMode.STRICT));
    }

    private void expectHintNotFound(Player player, String slug, int level) throws Exception {
        expectError(hint(player, slug, level), 404, "HINT_NOT_FOUND", "힌트를 찾을 수 없어요.")
                .andExpect(jsonPath("$.instance").value("/api/problems/" + slug + "/hints/" + level));
    }

    /** player는 battleId 대결에 참여 중이라 이 힌트를 열지 못한다. */
    private void expectLocked(Player player, String slug, int level, long battleId) throws Exception {
        expectError(hint(player, slug, level), 409, "PRACTICE_HINTS_LOCKED", LOCKED_DETAIL)
                .andExpect(jsonPath("$.battleId").value(battleId));
    }

    private static ResultActions expectError(ResultActions result, int status, String code, String detail)
            throws Exception {
        return result.andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.detail").value(detail));
    }

    private void saveProblem(String slug, List<String> hints) {
        savedProblems.add(problemRepository.save(new Problem(
                new ProblemDefinition(slug, "연습 힌트 확인용", "본문", 1000, 128, hints, List.of(), "0".repeat(64)),
                Instant.now())));
    }

    /**
     * 새 사용자와 그 토큰. 한 사람은 끝나지 않은 대결에 하나만 들어갈 수 있고 DB는 다른 테스트와 함께 쓰므로, 테스트마다
     * 닉네임이 다른 사용자를 만든다. 다른 테스트의 닉네임(BattleClient의 "host_1" 등)과 겹치지 않게 앞에 "hint_"를 붙인다.
     */
    private Player newPlayer(String label) {
        String nickname = "hint_" + label + "_" + Integer.toString(PLAYER_SEQUENCE.incrementAndGet(), 36);
        User user = userService.findOrCreate(nickname);
        return new Player(user.getId(), "Bearer " + jwtTokenService.issue(user).getTokenValue());
    }

    /**
     * 테스트용 사용자.
     *
     * @param bearer Authorization 헤더에 넣을 값
     */
    private record Player(long id, String bearer) {
    }
}
