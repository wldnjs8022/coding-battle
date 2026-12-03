package com.codingbattle.api.battle;

import static com.codingbattle.api.battle.BattleClient.idOf;
import static com.codingbattle.api.battle.BattleClient.list;
import static com.codingbattle.api.battle.BattleClient.longOf;
import static com.codingbattle.api.battle.BattleClient.map;
import static com.codingbattle.api.battle.BattleClient.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codingbattle.api.BattleMessages;
import com.codingbattle.api.FakeWorker;
import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.TestClock;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.battle.BattleClient.Player;
import com.codingbattle.api.user.UserService;
import com.codingbattle.common.judge.Verdict;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * 대결 REST API의 계약을 확인한다. 상태 코드, 응답 JSON의 모양(web/src/api/types.ts와 같은 필드), 에러 코드, 언제 무엇을
 * 받고 거절하는지. 점수와 종료 조건은 BattleFlowTest가, 동시에 일어나는 일은 BattleConcurrencyTest가 본다.
 */
@IntegrationTest
class BattleApiTest {

    private static final String SLUG = "sum-two";
    private static final String UTC_TIMESTAMP = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z";
    private static final String[] VIEW_FIELDS = {
            "id", "inviteCode", "status", "problem", "startsAt", "endsAt", "serverNow", "rules", "me", "opponent",
            "mySubmissions", "opponentSubmissions", "myHints", "aiHintRequestedAt", "result"};
    private static final String[] PARTICIPANT_FIELDS = {
            "userId", "nickname", "host", "ready", "wrongCount", "hintsUsed", "aiHintUsed", "solved", "solvedAt",
            "scoreSeconds"};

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
    BattleFinishers finishers;

    private BattleClient client;

    /** 이 테스트가 붙잡아 둔 채점. 테스트가 중간에 실패해도 @AfterEach가 모두 풀어 준다. */
    private final List<CountDownLatch> holds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        client = new BattleClient(mockMvc, jsonMapper, userService, jwtTokenService, clock);
    }

    @AfterEach
    void releaseHeldJudging() {
        holds.forEach(CountDownLatch::countDown);
        finishers.useConfigured();
    }

    @Test
    void aNewRoomWaitsForAnOpponentWithAnInviteCode() throws Exception {
        Player host = client.newPlayer("host");

        MvcResult result = client.create(host, SLUG)
                .andExpect(status().isCreated())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn();

        Map<String, Object> view = read(result);
        long battleId = idOf(view);
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo("/api/battles/" + battleId);
        assertThat(view).containsOnlyKeys(VIEW_FIELDS)
                .containsEntry("status", "WAITING")
                .containsEntry("startsAt", null)
                .containsEntry("endsAt", null)
                .containsEntry("opponent", null)
                .containsEntry("mySubmissions", List.of())
                .containsEntry("opponentSubmissions", List.of())
                .containsEntry("myHints", List.of())
                .containsEntry("aiHintRequestedAt", null)
                .containsEntry("result", null);
        assertThat((String) view.get("inviteCode")).matches("[A-HJ-NP-Z2-9]{6}");
        assertThat((String) view.get("serverNow")).matches(UTC_TIMESTAMP);
        assertThat(map(view, "problem")).isEqualTo(Map.of(
                "slug", SLUG, "title", "두 정수의 합", "timeLimitMs", 1000, "memoryMb", 128));
        // 통합 테스트는 AI 힌트를 가짜 클라이언트로 켜 둔다(FakeAiHintClient). 벌점은 기본값 10분이다.
        assertThat(map(view, "rules")).isEqualTo(Map.of(
                "durationSeconds", 1800, "countdownSeconds", 5, "wrongPenaltySeconds", 300,
                "hintPenaltySeconds", List.of(180, 420), "hintCount", 2,
                "aiHintEnabled", true, "aiHintPenaltySeconds", 600));
        assertThat(map(view, "me")).containsOnlyKeys(PARTICIPANT_FIELDS)
                .containsEntry("userId", (int) host.id())
                .containsEntry("nickname", host.nickname())
                .containsEntry("host", true)
                .containsEntry("ready", false)
                .containsEntry("wrongCount", 0)
                .containsEntry("hintsUsed", 0)
                .containsEntry("aiHintUsed", false)
                .containsEntry("solved", false)
                .containsEntry("solvedAt", null)
                .containsEntry("scoreSeconds", null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"problemSlug\": null}", "{}"})
    void withoutAProblemTheServerPicksOne(String body) throws Exception {
        Player host = client.newPlayer("random");

        Map<String, Object> view = read(mockMvc.perform(post("/api/battles")
                        .header(HttpHeaders.AUTHORIZATION, host.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn());

        assertThat(map(view, "problem").get("slug")).isIn("max-number", "sum-two");
    }

    @Test
    void anUnknownProblemIsNotFound() throws Exception {
        expectError(client.create(client.newPlayer("noproblem"), "no-such-problem"),
                404, "PROBLEM_NOT_FOUND", "문제를 찾을 수 없어요.");
    }

    @Test
    void theOpponentJoinsWithTheCodeInAnyCase() throws Exception {
        Player host = client.newPlayer("host");
        Player guest = client.newPlayer("guest");
        Map<String, Object> created = client.createOk(host, SLUG);
        long battleId = idOf(created);
        String code = (String) created.get("inviteCode");

        Map<String, Object> joined = client.joinOk(guest, "  " + code.toLowerCase() + " ");

        assertThat(idOf(joined)).isEqualTo(battleId);
        assertThat(map(joined, "me")).containsEntry("userId", (int) guest.id()).containsEntry("host", false);
        assertThat(map(joined, "opponent")).containsEntry("userId", (int) host.id()).containsEntry("host", true);
        assertThat(map(client.viewOk(host, battleId), "opponent"))
                .containsOnlyKeys(PARTICIPANT_FIELDS)
                .containsEntry("nickname", guest.nickname());
        assertThat(messages.toBattle(battleId)).containsExactly(Map.of(
                "type", "PLAYER_JOINED", "battleId", (int) battleId,
                "userId", (int) guest.id(), "nickname", guest.nickname()));

        // 이미 참가자면 다시 들어가도 같은 화면이고, 소식은 다시 나가지 않는다.
        assertThat(idOf(client.joinOk(guest, code))).isEqualTo(battleId);
        assertThat(idOf(client.joinOk(host, code))).isEqualTo(battleId);
        assertThat(messages.toBattle(battleId, "PLAYER_JOINED")).hasSize(1);
    }

    @Test
    void aCodeWithoutARoomIsNotFound() throws Exception {
        // 0과 O는 초대 코드에 쓰지 않으므로 이런 방은 있을 수 없다.
        expectError(client.join(client.newPlayer("lost"), "0O0O0O"),
                404, "INVITE_CODE_NOT_FOUND", "초대 코드에 맞는 방이 없어요.");
        expectError(client.join(client.newPlayer("blank"), " "), 400, "INVALID_REQUEST", "초대 코드를 입력해 주세요.");
    }

    @Test
    void aThirdPlayerFindsTheRoomFull() throws Exception {
        Map<String, Object> created = client.createOk(client.newPlayer("host"), SLUG);
        String code = (String) created.get("inviteCode");
        client.joinOk(client.newPlayer("guest"), code);

        expectError(client.join(client.newPlayer("third"), code), 409, "BATTLE_FULL", "방이 가득 찼어요.");
    }

    @Test
    void aStartedRoomCannotBeJoined() throws Exception {
        Player host = client.newPlayer("host");
        long battleId = client.start(host, client.newPlayer("guest"), SLUG);
        String code = (String) client.viewOk(host, battleId).get("inviteCode");

        expectError(client.join(client.newPlayer("late"), code),
                409, "BATTLE_ALREADY_STARTED", "이미 시작했거나 끝난 대결이에요.");
    }

    @Test
    void aPlayerCanBeInOnlyOneUnfinishedBattle() throws Exception {
        Player host = client.newPlayer("busy");
        Player guest = client.newPlayer("busy");
        String othersCode = (String) client.createOk(client.newPlayer("other"), SLUG).get("inviteCode");
        Map<String, Object> created = client.createOk(host, SLUG);
        long battleId = idOf(created);

        // 기다리는 방(WAITING)에 있으면 만들기도, 다른 방에 들어가기도 막는다. 응답에 이미 참여 중인 대결의 번호가 있어
        // 화면이 그리로 안내할 수 있다.
        expectAlreadyInBattle(host, othersCode, battleId);

        // 시작한 대결(IN_PROGRESS, 여기서는 카운트다운 중)도 끝나지 않은 대결이다. 두 사람 모두 막힌다.
        client.joinOk(guest, (String) created.get("inviteCode"));
        client.readyOk(host, battleId);
        Map<String, Object> started = client.readyOk(guest, battleId);
        expectAlreadyInBattle(host, othersCode, battleId);
        expectAlreadyInBattle(guest, othersCode, battleId);

        // 시간은 끝났지만 채점 중인 제출을 기다리는 대결(FINISHING)도 그렇다.
        clock.advanceTo(Instant.parse((String) started.get("startsAt")));
        String pending = FakeWorker.uniqueCode("busy-pending");
        CountDownLatch release = new CountDownLatch(1);
        holds.add(release);
        fakeWorker.holdBeforeDone(pending, release);
        client.submitOk(host, battleId, pending);
        clock.advanceTo(Instant.parse((String) started.get("endsAt")));
        client.awaitStatus(host, battleId, "FINISHING");
        expectAlreadyInBattle(host, othersCode, battleId);

        // 대결이 끝나면(FINISHED) 다시 만들 수 있다.
        release.countDown();
        client.awaitStatus(host, battleId, "FINISHED");
        assertThat(idOf(client.createOk(host, SLUG))).isNotEqualTo(battleId);
    }

    /** player는 battleId 대결에 있어서 새 방을 만들지도, 다른 방(othersCode)에 들어가지도 못한다. */
    private void expectAlreadyInBattle(Player player, String othersCode, long battleId) throws Exception {
        expectError(client.create(player, SLUG), 409, "ALREADY_IN_BATTLE", "이미 참여 중인 대결이 있어요.")
                .andExpect(jsonPath("$.battleId").value(battleId));
        expectError(client.join(player, othersCode), 409, "ALREADY_IN_BATTLE", "이미 참여 중인 대결이 있어요.")
                .andExpect(jsonPath("$.battleId").value(battleId));
    }

    @Test
    void theBattleStartsOnceBothPlayersAreReady() throws Exception {
        Player host = client.newPlayer("host");
        Player guest = client.newPlayer("guest");
        Map<String, Object> created = client.createOk(host, SLUG);
        long battleId = idOf(created);

        // 혼자서는 준비해도 시작하지 않는다.
        Map<String, Object> hostReady = client.readyOk(host, battleId);
        assertThat(hostReady).containsEntry("status", "WAITING");
        assertThat(map(hostReady, "me")).containsEntry("ready", true);
        client.joinOk(guest, (String) created.get("inviteCode"));
        // 이미 준비했으면 아무것도 바뀌지 않는다.
        client.readyOk(host, battleId);
        assertThat(messages.toBattle(battleId, "PLAYER_READY")).hasSize(1);

        Map<String, Object> started = client.readyOk(guest, battleId);

        assertThat(started).containsEntry("status", "IN_PROGRESS");
        Instant serverNow = Instant.parse((String) started.get("serverNow"));
        Instant startsAt = Instant.parse((String) started.get("startsAt"));
        Instant endsAt = Instant.parse((String) started.get("endsAt"));
        assertThat(startsAt).isEqualTo(serverNow.plusSeconds(5));
        assertThat(endsAt).isEqualTo(startsAt.plus(Duration.ofMinutes(30)));
        assertThat(messages.toBattle(battleId)).extracting(message -> message.get("type"))
                .containsExactly("PLAYER_READY", "PLAYER_JOINED", "PLAYER_READY", "BATTLE_STARTED");
        assertThat(messages.toBattle(battleId, "BATTLE_STARTED")).containsExactly(Map.of(
                "type", "BATTLE_STARTED", "battleId", (int) battleId, "startsAt", started.get("startsAt"),
                "endsAt", started.get("endsAt"), "serverNow", started.get("serverNow"), "problemSlug", SLUG));
        // 소식에 실은 시각과 GET으로 읽은 시각은 글자까지 같다.
        assertThat(client.viewOk(host, battleId)).containsEntry("startsAt", started.get("startsAt"));

        expectError(client.ready(host, battleId), 409, "BATTLE_ALREADY_STARTED", "이미 시작했거나 끝난 대결이에요.");
    }

    @Test
    void onlyParticipantsCanSeeOrTouchABattle() throws Exception {
        Player host = client.newPlayer("host");
        long battleId = idOf(client.createOk(host, SLUG));
        Player stranger = client.newPlayer("stranger");

        // 참가자가 아니면 대결이 있어도 없는 것처럼 404로 답한다.
        for (ResultActions attempt : List.of(
                client.view(stranger, battleId),
                client.ready(stranger, battleId),
                client.submit(stranger, battleId, FakeWorker.uniqueCode("stranger")),
                client.hint(stranger, battleId),
                client.aiHint(stranger, battleId, ""),
                client.leave(stranger, battleId),
                client.forfeit(stranger, battleId))) {
            expectError(attempt, 404, "BATTLE_NOT_FOUND", "대결을 찾을 수 없어요.");
        }
        expectError(mockMvc.perform(get("/api/battles/abc").header(HttpHeaders.AUTHORIZATION, host.bearer())),
                404, "BATTLE_NOT_FOUND", "대결을 찾을 수 없어요.");
        expectError(client.view(host, Long.MAX_VALUE), 404, "BATTLE_NOT_FOUND", "대결을 찾을 수 없어요.");
    }

    @Test
    void submissionsAreAcceptedOnlyBetweenTheStartAndTheEnd() throws Exception {
        Player host = client.newPlayer("host");
        Player guest = client.newPlayer("guest");
        Map<String, Object> created = client.createOk(host, SLUG);
        long battleId = idOf(created);

        // 방에서 기다리는 중
        expectError(client.submit(host, battleId, FakeWorker.uniqueCode("waiting")),
                409, "BATTLE_NOT_STARTED", "아직 대결이 시작되지 않았어요.");
        expectError(client.hint(host, battleId), 409, "BATTLE_NOT_STARTED", "아직 대결이 시작되지 않았어요.");

        // 둘 다 준비했지만 카운트다운 중
        client.joinOk(guest, (String) created.get("inviteCode"));
        client.readyOk(host, battleId);
        Map<String, Object> started = client.readyOk(guest, battleId);
        expectError(client.submit(host, battleId, FakeWorker.uniqueCode("countdown")),
                409, "BATTLE_NOT_STARTED", "아직 대결이 시작되지 않았어요.");

        // 시작 시각부터는 받는다. 틀린 답으로 내서 대결이 끝나지 않게 한다.
        clock.advanceTo(Instant.parse((String) started.get("startsAt")));
        String code = FakeWorker.uniqueCode("in-time");
        fakeWorker.willFinish(code, Verdict.WA, "01", 3, null);
        MvcResult accepted = client.submit(host, battleId, code)
                .andExpect(status().isAccepted())
                .andReturn();
        Map<String, Object> body = read(accepted);
        long submissionId = idOf(body);
        assertThat(body).containsOnlyKeys("id", "status").containsEntry("status", "PENDING");
        assertThat(accepted.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo("/api/submissions/" + submissionId);
        // 저장될 때 PENDING으로 한 번 나간다(채점이 끝나면 DONE으로 한 번 더 나간다).
        assertThat(messages.toBattle(battleId, "OPPONENT_SUBMITTED"))
                .filteredOn(message -> "PENDING".equals(message.get("status")))
                .singleElement()
                .satisfies(message -> assertThat(message)
                        .containsOnlyKeys("type", "battleId", "userId", "submissionId", "submittedAt", "status", "verdict")
                        .containsEntry("battleId", (int) battleId)
                        .containsEntry("userId", (int) host.id())
                        .containsEntry("submissionId", (int) submissionId)
                        .containsEntry("submittedAt", started.get("startsAt"))
                        .containsEntry("verdict", null));

        // 종료 시각부터는 받지 않는다(그사이 스케줄러가 대결을 끝냈을 수도 있다. 어느 쪽이든 BATTLE_OVER다).
        client.awaitJudged(host, battleId, submissionId);
        clock.advanceTo(Instant.parse((String) started.get("endsAt")));
        expectError(client.submit(host, battleId, FakeWorker.uniqueCode("too-late")), 409, "BATTLE_OVER", "대결이 끝났어요.");
        expectError(client.hint(guest, battleId), 409, "BATTLE_OVER", "대결이 끝났어요.");
    }

    @Test
    void aPlayerWhoSolvedCanNeitherSubmitNorOpenHints() throws Exception {
        Player host = client.newPlayer("solver");
        Player guest = client.newPlayer("slow");
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        clock.advance(Duration.ofSeconds(10));
        // 틀린 제출 하나 뒤에 맞혀서 점수가 310이 되게 한다. 상대는 지금 맞히면 10이라 아직 이길 수 있어 대결이 이어진다.
        String wrong = FakeWorker.uniqueCode("wrong-first");
        fakeWorker.willFinish(wrong, Verdict.WA, "02", 4, null);
        client.awaitJudged(host, battleId, client.submitOk(host, battleId, wrong));
        long accepted = client.submitOk(host, battleId, FakeWorker.uniqueCode("then-right"));
        Map<String, Object> view = client.awaitJudged(host, battleId, accepted);
        assertThat(view).containsEntry("status", "IN_PROGRESS");
        assertThat(map(view, "me")).containsEntry("solved", true).containsEntry("scoreSeconds", 310);

        expectError(client.submit(host, battleId, FakeWorker.uniqueCode("again")), 409, "ALREADY_SOLVED", "이미 맞혔어요.");
        expectError(client.hint(host, battleId), 409, "ALREADY_SOLVED", "이미 맞혔어요.");
    }

    @Test
    void aBattleSubmissionFollowsThePracticeRulesForCode() throws Exception {
        Player host = client.newPlayer("rules");
        long battleId = client.startAndSkipCountdown(host, client.newPlayer("rival"), SLUG);

        expectError(client.submit(host, battleId, " \n "), 400, "INVALID_REQUEST", "코드를 입력해 주세요.");
        expectError(client.submit(host, battleId, "가".repeat(21_846)),
                400, "INVALID_REQUEST", "코드는 64KB까지 제출할 수 있어요.");
        // 본문이 1MiB를 넘으면 끝까지 읽지 않고 413으로 거절한다.
        expectError(client.submit(host, battleId, "a".repeat(1024 * 1024)),
                413, "REQUEST_TOO_LARGE", "요청이 너무 커요. 코드는 64KB까지 제출할 수 있어요.");
    }

    @Test
    void battleSubmissionsStayOutOfThePracticeHistoryButCanBeOpened() throws Exception {
        Player host = client.newPlayer("history");
        long battleId = client.startAndSkipCountdown(host, client.newPlayer("rival"), SLUG);
        String code = FakeWorker.uniqueCode("battle-history");
        fakeWorker.willFinish(code, Verdict.WA, "03", 9, "3번 테스트의 출력이 달라요.");
        long submissionId = client.submitOk(host, battleId, code);
        client.awaitJudged(host, battleId, submissionId);

        // 연습 화면의 제출 목록에는 대결 제출이 없다. 들어 있으면 채점 중인 대결 제출이 연습 화면을 막는다.
        mockMvc.perform(get("/api/submissions").param("problemSlug", SLUG).header(HttpHeaders.AUTHORIZATION, host.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + submissionId + ")]").isEmpty());
        // 낸 사람은 제출 하나를 코드와 설명까지 볼 수 있다.
        mockMvc.perform(get("/api/submissions/{id}", submissionId).header(HttpHeaders.AUTHORIZATION, host.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.verdict").value("WA"))
                .andExpect(jsonPath("$.message").value("3번 테스트의 출력이 달라요."));
    }

    @Test
    void leavingBeforeTheStartClosesTheRoom() throws Exception {
        Player host = client.newPlayer("host");
        Player guest = client.newPlayer("leaver");
        Map<String, Object> created = client.createOk(host, SLUG);
        long battleId = idOf(created);
        client.joinOk(guest, (String) created.get("inviteCode"));

        Map<String, Object> view = client.leaveOk(guest, battleId);

        assertThat(view).containsEntry("status", "CANCELLED").containsEntry("startsAt", null);
        assertThat(map(view, "result"))
                .containsEntry("winnerUserId", null)
                .containsEntry("finishReason", "CANCELLED")
                .containsEntry("finishedAt", view.get("serverNow"));
        assertThat(client.viewOk(host, battleId)).containsEntry("status", "CANCELLED");
        assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).singleElement().satisfies(message -> {
            assertThat(message).containsEntry("status", "CANCELLED")
                    .containsEntry("winnerUserId", null)
                    .containsEntry("finishReason", "CANCELLED");
            assertThat(list(message, "participants")).extracting(participant -> participant.get("userId"))
                    .containsExactly((int) host.id(), (int) guest.id());
        });
        // 이미 닫힌 방에서 나가기가 다시 와도(같은 요청을 두 번 보냈거나 상대도 눌렀다) 같은 화면이고, 소식은 다시 나가지 않는다.
        assertThat(client.leaveOk(guest, battleId)).containsEntry("status", "CANCELLED");
        assertThat(client.leaveOk(host, battleId)).containsEntry("status", "CANCELLED")
                .containsEntry("result", view.get("result"));
        assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).hasSize(1);
        expectError(client.forfeit(host, battleId), 409, "BATTLE_OVER", "대결이 끝났어요.");
        expectError(client.ready(host, battleId), 409, "BATTLE_ALREADY_STARTED", "이미 시작했거나 끝난 대결이에요.");
        // 닫힌 방은 끝난 대결이라 둘 다 새 방을 만들 수 있다.
        client.createOk(host, SLUG);
        client.createOk(guest, SLUG);
    }

    /**
     * 나가기는 시작하기 전에만 된다. 대기실 화면에서 나가기를 누른 사이 상대가 준비해 대결이 시작됐다면, 그 요청은 방을 닫지도
     * 기권이 되지도 않고 409로 끝난다. 대결은 그대로 이어진다.
     */
    @Test
    void leavingAfterTheOpponentsReadyStartedTheBattleIsRefused() throws Exception {
        Player host = client.newPlayer("leaver");
        Player guest = client.newPlayer("readier");
        Map<String, Object> created = client.createOk(host, SLUG);
        long battleId = idOf(created);
        client.readyOk(host, battleId);
        client.joinOk(guest, (String) created.get("inviteCode"));
        Map<String, Object> started = client.readyOk(guest, battleId);
        assertThat(started).containsEntry("status", "IN_PROGRESS");

        // 카운트다운 중
        expectError(client.leave(host, battleId), 409, "BATTLE_ALREADY_STARTED", "이미 시작했거나 끝난 대결이에요.");
        assertThat(client.viewOk(host, battleId)).containsEntry("status", "IN_PROGRESS").containsEntry("result", null);
        assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).isEmpty();

        // 시작 시각이 지난 뒤
        clock.advanceTo(Instant.parse((String) started.get("startsAt")));
        expectError(client.leave(guest, battleId), 409, "BATTLE_ALREADY_STARTED", "이미 시작했거나 끝난 대결이에요.");
        assertThat(client.viewOk(guest, battleId)).containsEntry("status", "IN_PROGRESS");
        assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).isEmpty();

        // 끝난 대결에서는 "끝났다"로 답한다.
        client.forfeitOk(host, battleId);
        expectError(client.leave(guest, battleId), 409, "BATTLE_OVER", "대결이 끝났어요.");
        assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).singleElement()
                .satisfies(message -> assertThat(message).containsEntry("finishReason", "FORFEIT"));
    }

    /** 기권은 시작한 대결에서만 된다. 시작하기 전의 방을 닫는 것은 나가기다. */
    /** 기권은 대결을 끝내는 임계 구역이라 끝내기 방법(app.battle.finish-strategy)마다 같은 규칙으로 답하는지 본다. */
    @ParameterizedTest
    @EnumSource(FinishStrategy.class)
    void forfeitingBeforeTheStartIsRefused(FinishStrategy strategy) throws Exception {
        finishers.use(strategy);
        Player host = client.newPlayer("early");
        Player guest = client.newPlayer("guest");
        Map<String, Object> created = client.createOk(host, SLUG);
        long battleId = idOf(created);

        expectError(client.forfeit(host, battleId), 409, "BATTLE_NOT_STARTED", "아직 대결이 시작되지 않았어요.");
        client.joinOk(guest, (String) created.get("inviteCode"));
        client.readyOk(host, battleId);
        expectError(client.forfeit(guest, battleId), 409, "BATTLE_NOT_STARTED", "아직 대결이 시작되지 않았어요.");

        assertThat(client.viewOk(host, battleId)).containsEntry("status", "WAITING").containsEntry("result", null);
        assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(FinishStrategy.class)
    void forfeitingDuringTheBattleHandsTheWinToTheOpponent(FinishStrategy strategy) throws Exception {
        finishers.use(strategy);
        Player host = client.newPlayer("quitter");
        Player guest = client.newPlayer("winner");
        long battleId = client.start(host, guest, SLUG);

        // 카운트다운 중에도 기권할 수 있다.
        Map<String, Object> view = client.forfeitOk(host, battleId);

        assertThat(view).containsEntry("status", "FINISHED");
        assertThat(map(view, "result"))
                .containsEntry("winnerUserId", (int) guest.id())
                .containsEntry("finishReason", "FORFEIT");
        assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).singleElement().satisfies(message -> assertThat(message)
                .containsEntry("status", "FINISHED")
                .containsEntry("winnerUserId", (int) guest.id())
                .containsEntry("finishReason", "FORFEIT"));
        expectError(client.forfeit(guest, battleId), 409, "BATTLE_OVER", "대결이 끝났어요.");
        assertThat(longOf(map(client.viewOk(guest, battleId), "result"), "winnerUserId")).isEqualTo(guest.id());
    }

    @Test
    void everyBattleEndpointNeedsAToken() throws Exception {
        for (ResultActions attempt : List.of(
                mockMvc.perform(post("/api/battles").contentType(MediaType.APPLICATION_JSON).content("{}")),
                mockMvc.perform(post("/api/battles/join").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inviteCode\": \"ABCDEF\"}")),
                mockMvc.perform(get("/api/battles/1")),
                mockMvc.perform(post("/api/battles/1/ready")),
                mockMvc.perform(post("/api/battles/1/submissions").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\": \"x\"}")),
                mockMvc.perform(post("/api/battles/1/hints")),
                mockMvc.perform(post("/api/battles/1/ai-hint").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\": \"\"}")),
                mockMvc.perform(post("/api/battles/1/leave")),
                mockMvc.perform(post("/api/battles/1/forfeit")))) {
            attempt.andExpect(status().isUnauthorized())
                    .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                    .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        }
    }

    private static ResultActions expectError(ResultActions result, int status, String code, String detail)
            throws Exception {
        return result.andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.detail").value(detail));
    }
}
