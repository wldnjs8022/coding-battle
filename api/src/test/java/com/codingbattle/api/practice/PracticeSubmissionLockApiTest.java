package com.codingbattle.api.practice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codingbattle.api.FakeWorker;
import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.TestClock;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.battle.BattleService;
import com.codingbattle.api.battle.BattleStatus;
import com.codingbattle.api.battle.BattleView;
import com.codingbattle.api.submission.SubmissionRepository;
import com.codingbattle.api.submission.SubmissionStatus;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserService;
import com.codingbattle.common.judge.Verdict;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * 연습 제출(POST /api/submissions)의 잠금. 끝나지 않은 대결(WAITING, IN_PROGRESS, FINISHING)의 참가자는 어느 문제에도 연습
 * 제출을 할 수 없고(409 PRACTICE_SUBMISSIONS_LOCKED, 그 대결의 battleId를 싣는다), 대결이 끝나거나(FINISHED) 시작 전에 나가
 * 방이 닫히면(CANCELLED) 다시 낸다. 잠겼을 때 아무것도 적지 않는지(제출도, 채점 요청도), 읽기(제출 하나, 내 제출 목록)와
 * 대결 제출은 막지 않는지, 본문 검사와 문제 확인이 잠금보다 먼저인지도 본다.
 *
 * <p>대결은 PracticeHintApiTest처럼 BattleService로 만들고 끝낸다. 대결 제출 하나만은 그 API(POST
 * /api/battles/{id}/submissions)로 낸다. 연습 제출의 잠금이 그 길을 막지 않는지를 HTTP로 보려는 것이다. 대결 API의 JSON
 * 모양은 BattleApiTest가 본다.
 *
 * <p>테스트가 끝나면 받아진 제출이 모두 채점을 마치기를 기다린다(SubmissionApiTest처럼). 다음 테스트가 조용한 큐에서 시작하게
 * 하려는 것이다.
 */
@IntegrationTest
class PracticeSubmissionLockApiTest {

    private static final String LOCKED_DETAIL = "대결에 참여하는 동안에는 연습 화면에서 제출할 수 없어요. 대결이 끝나면 낼 수 있어요.";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final AtomicInteger PLAYER_SEQUENCE = new AtomicInteger();

    /** 대결이 쓰는 문제(테스트용 문제 폴더의 것). */
    private static final String BATTLE_SLUG = "sum-two";

    /** 대결이 쓰지 않는 문제. 잠금은 이 문제에도 걸린다. */
    private static final String OTHER_SLUG = "max-number";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    UserService userService;

    @Autowired
    JwtTokenService jwtTokenService;

    @Autowired
    BattleService battleService;

    @Autowired
    SubmissionRepository submissionRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    TestClock clock;

    @Autowired
    FakeWorker fakeWorker;

    /** 이 테스트가 붙잡아 둔 채점. 테스트가 중간에 실패해도 @AfterEach가 모두 풀어 준다. */
    private final List<CountDownLatch> holds = new ArrayList<>();

    /** 이 테스트에서 받아진 제출(연습과 대결). @AfterEach가 모두 채점을 마치기를 기다린다. */
    private final List<Long> acceptedIds = new ArrayList<>();

    @AfterEach
    void finishAllJudging() {
        holds.forEach(CountDownLatch::countDown);
        await().atMost(TIMEOUT)
                .until(() -> acceptedIds.stream().allMatch(id -> statusInDatabase(id) == SubmissionStatus.DONE));
    }

    @Test
    void aPlayerInNoBattleCanSubmitToAnyProblem() throws Exception {
        Player player = newPlayer("free");

        expectAccepted(player, BATTLE_SLUG);
        expectAccepted(player, OTHER_SLUG);
    }

    @Test
    void playersOfAWaitingRoomCannotSubmitToAnyProblem() throws Exception {
        Player host = newPlayer("host");
        Player guest = newPlayer("guest");
        Player stranger = newPlayer("stranger");
        long madeBeforeJoining = expectAccepted(host, BATTLE_SLUG);

        BattleView room = battleService.create(host.id(), BATTLE_SLUG);

        assertThat(room.status()).isEqualTo(BattleStatus.WAITING);
        // 에러 본문 전체. 다른 에러와 같은 모양에 그 대결의 번호(battleId)만 더해진다.
        Map<String, Object> locked = new LinkedHashMap<>();
        locked.put("type", "about:blank");
        locked.put("title", "Conflict");
        locked.put("status", 409);
        locked.put("detail", LOCKED_DETAIL);
        locked.put("instance", "/api/submissions");
        locked.put("code", "PRACTICE_SUBMISSIONS_LOCKED");
        locked.put("battleId", room.id());
        submitExpectingNothingSaved(host, BATTLE_SLUG)
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content().json(jsonMapper.writeValueAsString(locked), JsonCompareMode.STRICT));
        // 대결의 문제만이 아니라 어느 문제든 막는다. 그래야 어느 문제가 막혔는지로 방의 문제가 드러나지 않는다.
        expectLocked(host, OTHER_SLUG, room.id());
        // 거절된 제출은 내 제출 목록에도 없다. 들어가기 전에 낸 것만 그대로 있다.
        assertThat(idsOf(list(host, BATTLE_SLUG))).containsExactly(madeBeforeJoining);
        assertThat(list(host, OTHER_SLUG)).isEmpty();

        // 들어온 사람도 막힌다. 그 대결에 없는 사람은 그대로 낸다.
        battleService.join(guest.id(), room.inviteCode());
        expectLocked(guest, BATTLE_SLUG, room.id());
        expectLocked(guest, OTHER_SLUG, room.id());
        expectAccepted(stranger, BATTLE_SLUG);

        // 시작하기 전에 나가면 방이 닫힌다(CANCELLED). 끝난 대결이라 두 사람 모두 다시 낸다.
        assertThat(battleService.leave(guest.id(), room.id()).status()).isEqualTo(BattleStatus.CANCELLED);
        expectAccepted(host, OTHER_SLUG);
        expectAccepted(guest, BATTLE_SLUG);
    }

    @Test
    void playersOfAStartedBattleCannotSubmitUntilItIsOver() throws Exception {
        Player host = newPlayer("host");
        Player guest = newPlayer("guest");
        Player stranger = newPlayer("stranger");
        long battleId = start(host, guest);

        // 둘 다 준비하면 IN_PROGRESS다. 시작 시각 전의 카운트다운도 그렇다. 잠금은 시각이 아니라 상태만 본다.
        assertThat(clock.instant()).isBefore(Objects.requireNonNull(battleService.view(host.id(), battleId).startsAt()));
        expectLocked(host, BATTLE_SLUG, battleId);
        expectLocked(host, OTHER_SLUG, battleId);
        expectLocked(guest, BATTLE_SLUG, battleId);
        expectLocked(guest, OTHER_SLUG, battleId);
        expectAccepted(stranger, OTHER_SLUG);

        // 기권으로 끝나면(FINISHED) 두 사람 모두 다시 낸다.
        assertThat(battleService.forfeit(host.id(), battleId).status()).isEqualTo(BattleStatus.FINISHED);
        expectAccepted(host, BATTLE_SLUG);
        expectAccepted(guest, OTHER_SLUG);
    }

    /** 시간은 끝났지만 채점 중인 제출을 기다리는 대결(FINISHING)도 끝나지 않은 대결이다. */
    @Test
    void playersOfABattleWaitingForAResultCannotSubmit() throws Exception {
        Player host = newPlayer("host");
        Player guest = newPlayer("guest");
        long battleId = start(host, guest);
        BattleView started = battleService.view(host.id(), battleId);
        clock.advanceTo(Objects.requireNonNull(started.startsAt()));
        String pending = FakeWorker.uniqueCode("practice-submit-finishing");
        CountDownLatch release = hold();
        fakeWorker.holdBeforeDone(pending, release);
        acceptedIds.add(battleService.submit(host.id(), battleId, pending).id());
        clock.advanceTo(Objects.requireNonNull(started.endsAt()));
        awaitStatus(host, battleId, BattleStatus.FINISHING);

        expectLocked(host, BATTLE_SLUG, battleId);
        expectLocked(guest, OTHER_SLUG, battleId);

        // 채점 결과가 오면 FINISHED가 되고 두 사람 모두 다시 낸다.
        release.countDown();
        awaitStatus(host, battleId, BattleStatus.FINISHED);
        expectAccepted(host, BATTLE_SLUG);
        expectAccepted(guest, OTHER_SLUG);
    }

    /** 대결 제출은 SubmissionService#submit을 거치지 않으므로, 연습 제출이 잠긴 바로 그 사람도 대결에는 낸다. */
    @Test
    void theSamePlayerCanStillSubmitToTheBattle() throws Exception {
        Player host = newPlayer("host");
        Player guest = newPlayer("guest");
        long battleId = start(host, guest);
        clock.advanceTo(Objects.requireNonNull(battleService.view(host.id(), battleId).startsAt()));
        // 틀린 답으로 채점되게 해서 대결을 진행 중으로 둔다. 맞히면 시계가 시작 시각에 멈춰 있어 상대가 지금 맞혀도 이길 수
        // 없으므로 대결이 바로 끝난다(OPPONENT_CANNOT_WIN).
        String wrong = FakeWorker.uniqueCode("battle-wrong-answer");
        fakeWorker.willFinish(wrong, Verdict.WA, "01", 1, "1번 테스트의 출력이 달라요.");

        expectLocked(host, BATTLE_SLUG, battleId);
        long battleSubmissionId = submitToBattle(host, battleId, wrong);

        // 대결 제출은 받아져 그 대결에 들어갔다. 연습 제출은 그대로 잠겨 있다.
        assertThat(battleService.view(host.id(), battleId).mySubmissions())
                .extracting(BattleView.MySubmission::id)
                .containsExactly(battleSubmissionId);
        expectLocked(host, BATTLE_SLUG, battleId);
    }

    /** 읽기는 잠그지 않는다. 들어가기 전에 낸 연습 제출은 잠긴 동안에도 채점되고, 목록과 제출 하나로 그 결과를 읽는다. */
    @Test
    void aPracticeSubmissionMadeBeforeJoiningIsStillJudgedAndReadable() throws Exception {
        Player host = newPlayer("host");
        Player guest = newPlayer("guest");
        // 대결이 시작한 뒤에야 채점을 시작하도록 붙잡아 둔다.
        String code = FakeWorker.uniqueCode("practice-before-joining");
        CountDownLatch startJudging = hold();
        fakeWorker.holdBeforeJudging(code, startJudging);
        long id = expectAccepted(host, BATTLE_SLUG, code);

        long battleId = start(host, guest);

        expectLocked(host, BATTLE_SLUG, battleId);
        assertThat(idsOf(list(host, BATTLE_SLUG))).containsExactly(id);
        assertThat(detail(host, id)).containsEntry("status", "PENDING").containsEntry("code", code);

        startJudging.countDown();
        Map<String, Object> done = await().atMost(TIMEOUT)
                .until(() -> detail(host, id), body -> "DONE".equals(body.get("status")));
        assertThat(done).containsEntry("verdict", "AC").containsEntry("code", code);
        List<Map<String, Object>> items = list(host, BATTLE_SLUG);
        assertThat(idsOf(items)).containsExactly(id);
        assertThat(items.getFirst()).containsEntry("status", "DONE").containsEntry("verdict", "AC");
        // 결과가 와도 대결이 끝나기 전에는 잠금 그대로다.
        expectLocked(host, BATTLE_SLUG, battleId);
    }

    /**
     * 잠겨 있어도 본문과 문제를 먼저 본다. 본문이 1MiB를 넘으면 413, 본문 검사에 걸리면 400(문장은 잠기지 않았을 때와 같다),
     * 문제가 없으면 404이고, 모두 맞아야 잠금(409)에 닿는다. 401(토큰이 없거나 토큰의 사용자가 없다)은 SubmissionApiTest가
     * 본다. 사용자가 없는데 잠긴 경우는 만들 수 없다. 참가자 행이 사용자 행을 가리키므로(외래 키) 참여 중인 사람은 지울 수
     * 없다.
     */
    @Test
    void theBodyAndTheProblemAreCheckedBeforeTheLock() throws Exception {
        Player host = newPlayer("host");
        BattleView room = battleService.create(host.id(), BATTLE_SLUG);

        String hugeBody = "{\"problemSlug\":\"sum-two\",\"code\":\"" + "a".repeat(1024 * 1024) + "\"}";
        expectError(postJson(host, hugeBody), 413, "REQUEST_TOO_LARGE", "요청이 너무 커요. 코드는 64KB까지 제출할 수 있어요.");
        expectError(postJson(host, "{\"code\": \"public class Main {}\"}"), 400, "INVALID_REQUEST", "문제를 골라 주세요.");
        expectError(submit(host, BATTLE_SLUG, " \n\t "), 400, "INVALID_REQUEST", "코드를 입력해 주세요.");
        expectError(submit(host, OTHER_SLUG, "a".repeat(65_537)), 400, "INVALID_REQUEST", "코드는 64KB까지 제출할 수 있어요.");
        expectError(submit(host, "no-such-problem", FakeWorker.uniqueCode("unknown-problem")),
                404, "PROBLEM_NOT_FOUND", "문제를 찾을 수 없어요.");

        // 모두 맞는 요청이어야 잠금에 닿는다. 앞의 요청들도 아무것도 적지 않았다.
        expectLocked(host, BATTLE_SLUG, room.id());
        assertThat(countSubmissionsOf(host)).isZero();
    }

    /** host가 sum-two로 방을 만들고 guest가 들어와 둘 다 준비한 대결의 id. 시계는 돌리지 않으므로 아직 카운트다운 중이다. */
    private long start(Player host, Player guest) {
        BattleView room = battleService.create(host.id(), BATTLE_SLUG);
        battleService.join(guest.id(), room.inviteCode());
        battleService.ready(host.id(), room.id());
        assertThat(battleService.ready(guest.id(), room.id()).status()).isEqualTo(BattleStatus.IN_PROGRESS);
        return room.id();
    }

    /** 대결이 status가 될 때까지 기다린다(1초마다 도는 확인과 채점 결과는 따로 돈다). */
    private void awaitStatus(Player player, long battleId, BattleStatus status) {
        await().atMost(TIMEOUT).until(() -> battleService.view(player.id(), battleId).status(), status::equals);
    }

    private CountDownLatch hold() {
        CountDownLatch latch = new CountDownLatch(1);
        holds.add(latch);
        return latch;
    }

    /** player가 slug 문제에 새 코드로 연습 제출을 하고 받아진다(202). 받은 제출의 id다. */
    private long expectAccepted(Player player, String slug) throws Exception {
        return expectAccepted(player, slug, FakeWorker.uniqueCode("practice-accepted"));
    }

    private long expectAccepted(Player player, String slug, String code) throws Exception {
        MvcResult result = submit(player, slug, code)
                .andExpect(status().isAccepted())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn();
        long id = idOf(read(result));
        acceptedIds.add(id);
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo("/api/submissions/" + id);
        return id;
    }

    /** player는 battleId 대결에 참여 중이라 slug 문제에 연습 제출을 하지 못하고, 아무것도 적히지 않는다. */
    private void expectLocked(Player player, String slug, long battleId) throws Exception {
        expectError(submitExpectingNothingSaved(player, slug), 409, "PRACTICE_SUBMISSIONS_LOCKED", LOCKED_DETAIL)
                .andExpect(jsonPath("$.battleId").value(battleId));
    }

    /**
     * player가 slug 문제에 새 코드로 연습 제출을 한다. 받아지지 않을 요청이라 아무것도 적지 않아야 한다. 이 사람의 제출
     * 수(연습과 대결)가 그대로이고, 그 코드의 채점 요청(아웃박스)도 없는지 본다.
     */
    private ResultActions submitExpectingNothingSaved(Player player, String slug) throws Exception {
        String code = FakeWorker.uniqueCode("practice-refused");
        int before = countSubmissionsOf(player);
        ResultActions result = submit(player, slug, code);
        assertThat(countSubmissionsOf(player)).isEqualTo(before);
        assertThat(countJudgeRequestsWithCode(code)).isZero();
        return result;
    }

    private ResultActions submit(Player player, String slug, String code) throws Exception {
        return postJson(player, jsonMapper.writeValueAsString(Map.of("problemSlug", slug, "code", code)));
    }

    private ResultActions postJson(Player player, String body) throws Exception {
        return mockMvc.perform(post("/api/submissions")
                .header(HttpHeaders.AUTHORIZATION, player.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    /** player가 대결 API로 낸 대결 제출이 받아진다(202). 받은 제출의 id다. */
    private long submitToBattle(Player player, long battleId, String code) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/battles/{id}/submissions", battleId)
                        .header(HttpHeaders.AUTHORIZATION, player.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("code", code))))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn();
        long id = idOf(read(result));
        acceptedIds.add(id);
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo("/api/submissions/" + id);
        return id;
    }

    /** 내 제출 목록(GET /api/submissions?problemSlug=). 잠겨 있어도 200이다. */
    private List<Map<String, Object>> list(Player player, String slug) throws Exception {
        return read(mockMvc.perform(get("/api/submissions")
                        .param("problemSlug", slug)
                        .header(HttpHeaders.AUTHORIZATION, player.bearer()))
                .andExpect(status().isOk())
                .andReturn());
    }

    /** 제출 하나(GET /api/submissions/{id}). 잠겨 있어도 200이다. */
    private Map<String, Object> detail(Player player, long id) throws Exception {
        return read(mockMvc.perform(get("/api/submissions/{id}", id).header(HttpHeaders.AUTHORIZATION, player.bearer()))
                .andExpect(status().isOk())
                .andReturn());
    }

    private static ResultActions expectError(ResultActions result, int status, String code, String detail)
            throws Exception {
        return result.andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.detail").value(detail))
                .andExpect(jsonPath("$.instance").value("/api/submissions"));
    }

    private int countSubmissionsOf(Player player) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submissions WHERE user_id = ?", Integer.class, player.id());
    }

    private int countJudgeRequestsWithCode(String code) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE payload->>'$.code' = ?", Integer.class, code);
    }

    private SubmissionStatus statusInDatabase(long id) {
        return submissionRepository.findById(id).orElseThrow().getStatus();
    }

    private static <T> T read(MvcResult result) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$");
    }

    private static List<Long> idsOf(List<Map<String, Object>> items) {
        return items.stream().map(PracticeSubmissionLockApiTest::idOf).toList();
    }

    private static long idOf(Map<String, Object> body) {
        return ((Number) body.get("id")).longValue();
    }

    /**
     * 새 사용자와 그 토큰. 한 사람은 끝나지 않은 대결에 하나만 들어갈 수 있고 DB는 다른 테스트와 함께 쓰므로, 테스트마다
     * 닉네임이 다른 사용자를 만든다. 다른 테스트의 닉네임과 겹치지 않게 앞에 "psub_"를 붙인다(닉네임은 20자까지다).
     */
    private Player newPlayer(String label) {
        String nickname = "psub_" + label + "_" + Integer.toString(PLAYER_SEQUENCE.incrementAndGet(), 36);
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
