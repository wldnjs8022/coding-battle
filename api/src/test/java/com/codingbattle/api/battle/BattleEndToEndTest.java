package com.codingbattle.api.battle;

import static com.codingbattle.api.battle.BattleClient.TIMEOUT;
import static com.codingbattle.api.battle.BattleClient.idOf;
import static com.codingbattle.api.battle.BattleClient.list;
import static com.codingbattle.api.battle.BattleClient.map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.awaitility.Awaitility.await;

import com.codingbattle.api.BattleMessages;
import com.codingbattle.api.FakeWorker;
import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.TestClock;
import com.codingbattle.api.battle.StompTestClient.Connection;
import com.codingbattle.api.battle.StompTestClient.Subscription;
import com.codingbattle.common.judge.Verdict;
import com.codingbattle.common.problem.ProblemLoader;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 3단계의 완성 조건(브라우저 탭 두 개로 대결 한 판을 끝까지)을 테스트로 해 본다. 탭 하나가 하는 일을 그대로 따라 한다.
 *
 * <ul>
 *   <li>탭마다 HTTP로 로그인하고(POST /api/auth/login), 받은 JWT로 /ws에 STOMP로 연결한다.</li>
 *   <li>대결 화면에 들어가면 화면(BattleView)을 GET으로 먼저 받은 뒤 대결 토픽과 내 제출 결과 큐를 구독한다(계약의 순서).</li>
 *   <li>준비, 제출, 힌트는 모두 REST로 보내고, 상대의 움직임과 채점 결과는 STOMP 소식으로 받는다.</li>
 * </ul>
 *
 * <p>REST는 MockMvc가 아니라 실제로 떠 있는 서버(임의의 포트)에 진짜 HTTP로 보낸다. 채점은 FakeWorker가 정해 둔 판정으로
 * 하고(진짜 큐와 아웃박스를 거친다), 시간은 TestClock으로 돌린다. 시각은 모두 대결 시작 시각에서 흐른 초로 적는다.
 *
 * <p>이 판의 흐름(점수 = 정답을 낼 때까지 흐른 초 + 그 앞의 틀린 수 × 300 + 정답을 내기 전에 연 힌트의 벌점):
 * <pre>
 *  10초  방장: 컴파일 에러(CE)   벌점 없음
 *  20초  상대: 틀린 답(WA)       +300
 *  30초  방장: 1단계 힌트        +180
 *  50초  상대: 정답(AC)          상대 점수 50 + 300 = 350. 방장은 지금 맞혀도 50 + 180 = 230이라 아직 이길 수 있다
 *  60초  방장: 정답(AC)          방장 점수 60 + 180 = 240. 둘 다 맞혔으니 바로 끝난다(BOTH_SOLVED)
 * </pre>
 * 먼저 맞힌 쪽은 상대지만 점수가 낮은 방장이 이긴다.
 */
@IntegrationTest
class BattleEndToEndTest {

    private static final String SLUG = "sum-two";

    private static final String COMPILE_ERROR = """
            Main.java:3: error: ';' expected
                    int a = 1
                             ^
            1 error""";

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    TestClock clock;

    @Autowired
    FakeWorker fakeWorker;

    @Autowired
    BattleMessages messages;

    @Autowired
    SimpMessagingTemplate messagingTemplate;

    private final HttpClient httpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private StompTestClient stomp;

    @BeforeEach
    void setUp() {
        stomp = new StompTestClient(port, jsonMapper);
    }

    @AfterEach
    void closeTabs() {
        stomp.disconnectAll();
    }

    @Test
    void twoBrowserTabsPlayOneBattleToTheEnd() throws Exception {
        String firstHint = new ProblemLoader().load(Path.of(IntegrationTest.PROBLEMS_FIXTURE_DIR, SLUG)).hints().getFirst();

        // 탭 두 개가 각자 다른 닉네임으로 로그인한다.
        Tab host = logIn("e2e_host");
        Tab guest = logIn("e2e_guest");

        // 방장이 방을 만들고 대결 화면으로 간다.
        Response created = host.post("/api/battles", Map.of("problemSlug", SLUG));
        assertThat(created.status()).isEqualTo(201);
        long battleId = idOf(created.json());
        String inviteCode = (String) created.json().get("inviteCode");
        String battle = "/api/battles/" + battleId;
        assertThat(host.openRoom(battleId)).containsEntry("status", "WAITING").containsEntry("opponent", null);

        // 상대가 초대 코드로 들어온다. 사람이 옮겨 적듯 소문자로 넣어도 된다. 방장의 탭에는 들어왔다는 소식이 온다.
        Response joined = guest.post("/api/battles/join", Map.of("inviteCode", inviteCode.toLowerCase(Locale.ROOT)));
        assertThat(joined.status()).isEqualTo(200);
        assertThat(map(joined.json(), "opponent"))
                .containsEntry("userId", (int) host.userId())
                .containsEntry("host", true);
        assertThat(host.topic().awaitReceived("PLAYER_JOINED", 1)).containsExactly(Map.of(
                "type", "PLAYER_JOINED", "battleId", (int) battleId, "userId", (int) guest.userId(),
                "nickname", guest.nickname()));
        // 상대는 들어온 뒤에야(참가자가 된 뒤에야) 구독할 수 있어서 자기의 PLAYER_JOINED는 받지 않는다. 방장이 있다는 것은
        // 화면(GET)으로 안다.
        assertThat(map(guest.openRoom(battleId), "opponent")).containsEntry("nickname", host.nickname());

        // 둘 다 준비한다. 두 번째 준비가 시작 시각(지금 + 카운트다운 5초)과 종료 시각(시작 + 30분)을 정한다.
        assertThat(host.post(battle + "/ready", null).status()).isEqualTo(200);
        Response readied = guest.post(battle + "/ready", null);
        assertThat(readied.status()).isEqualTo(200);
        assertThat(readied.json()).containsEntry("status", "IN_PROGRESS");
        for (Tab tab : List.of(host, guest)) {
            assertThat(tab.topic().awaitReceived("BATTLE_STARTED", 1)).singleElement().satisfies(started -> assertThat(started)
                    .containsOnlyKeys("type", "battleId", "startsAt", "endsAt", "serverNow", "problemSlug")
                    .containsEntry("startsAt", readied.json().get("startsAt"))
                    .containsEntry("endsAt", readied.json().get("endsAt"))
                    .containsEntry("problemSlug", SLUG));
            assertThat(tab.topic().received("PLAYER_READY")).containsExactly(
                    Map.of("type", "PLAYER_READY", "battleId", (int) battleId, "userId", (int) host.userId()),
                    Map.of("type", "PLAYER_READY", "battleId", (int) battleId, "userId", (int) guest.userId()));
        }
        Map<String, Object> started = guest.topic().received("BATTLE_STARTED").getFirst();
        Instant startsAt = Instant.parse((String) started.get("startsAt"));
        assertThat(startsAt).isEqualTo(Instant.parse((String) started.get("serverNow")).plusSeconds(5));
        assertThat(Instant.parse((String) started.get("endsAt"))).isEqualTo(startsAt.plus(Duration.ofMinutes(30)));

        // 카운트다운 동안에는 아직 낼 수 없다.
        Response early = host.post(battle + "/submissions", Map.of("code", FakeWorker.uniqueCode("e2e-early")));
        assertThat(early.status()).isEqualTo(409);
        assertThat(early.json()).containsEntry("code", "BATTLE_NOT_STARTED");

        // 10초: 방장이 컴파일 에러(CE)를 낸다. 벌점은 없다. 컴파일러의 출력은 방장만 받는다.
        at(startsAt, 10);
        long hostCompileError = submit(host, battleId, "e2e-host-ce", Verdict.CE, null, null, COMPILE_ERROR);
        Map<String, Object> ceResult = awaitJudged(host, guest, hostCompileError);
        assertThat(ceResult).isEqualTo(submissionResult(battleId, hostCompileError, "CE", null, null, COMPILE_ERROR));

        // 20초: 상대가 틀린 답(WA)을 낸다. 벌점 300초. 실패한 테스트와 실행 시간도 낸 사람만 받는다.
        at(startsAt, 20);
        long guestWrong = submit(guest, battleId, "e2e-guest-wa", Verdict.WA, "03", 12, null);
        assertThat(awaitJudged(guest, host, guestWrong))
                .isEqualTo(submissionResult(battleId, guestWrong, "WA", "03", 12, null));

        // 30초: 방장이 1단계 힌트를 연다(벌점 180초). 본문은 응답으로 방장만 받고, 두 탭에는 "1단계를 열었다"만 간다.
        at(startsAt, 30);
        Response hint = host.post(battle + "/hints", null);
        assertThat(hint.status()).isEqualTo(200);
        assertThat(hint.json()).isEqualTo(Map.of("level", 1, "text", firstHint, "penaltySeconds", 180, "ai", false));
        for (Tab tab : List.of(host, guest)) {
            assertThat(tab.topic().awaitReceived("HINT_USED", 1)).containsExactly(Map.of(
                    "type", "HINT_USED", "battleId", (int) battleId, "userId", (int) host.userId(), "level", 1));
        }

        // 50초: 상대가 맞힌다(AC). 상대 점수 50 + 300 = 350. 방장은 지금 맞혀도 50 + 180 = 230이라 이길 수 있으니 계속한다.
        at(startsAt, 50);
        long guestAccepted = submit(guest, battleId, "e2e-guest-ac", Verdict.AC, null, 3, null);
        assertThat(awaitJudged(guest, host, guestAccepted))
                .isEqualTo(submissionResult(battleId, guestAccepted, "AC", null, 3, null));
        Response midway = host.get(battle);
        assertThat(midway.json()).containsEntry("status", "IN_PROGRESS").containsEntry("result", null);
        assertThat(map(midway.json(), "opponent")).containsEntry("solved", true).containsEntry("scoreSeconds", 350);

        // 60초: 방장이 맞힌다. 방장 점수 60 + 180 = 240. 둘 다 맞혔으니 스케줄러를 기다리지 않고 결과를 반영하면서 끝난다.
        at(startsAt, 60);
        long hostAccepted = submit(host, battleId, "e2e-host-ac", Verdict.AC, null, 4, null);
        assertThat(awaitJudged(host, guest, hostAccepted))
                .isEqualTo(submissionResult(battleId, hostAccepted, "AC", null, 4, null));

        // 종료 소식은 탭마다 한 번만 온다. 1초마다 도는 스케줄러가 몇 번 더 돌아도 다시 오지 않는다.
        for (Tab tab : List.of(host, guest)) {
            tab.topic().awaitReceived("BATTLE_FINISHED", 1);
        }
        await().during(Duration.ofMillis(1500)).atMost(TIMEOUT).until(() ->
                host.topic().received("BATTLE_FINISHED").size() == 1
                        && guest.topic().received("BATTLE_FINISHED").size() == 1);
        assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).hasSize(1);
        // 끝낸 것은 방장의 정답 결과를 반영한 쪽이다. 1초마다 도는 스케줄러(스레드 이름 scheduling-)였다면 결과가 나오고도
        // 다음 차례까지 기다린 것이다.
        assertThat(messages.sendersToBattle(battleId, "BATTLE_FINISHED"))
                .singleElement(InstanceOfAssertFactories.STRING)
                .doesNotStartWith(BattleMessages.SCHEDULER_THREAD_PREFIX);

        // 성적은 제출 시각으로 매긴다. 맞힌 시각은 정답을 낸 때(채점이 끝난 때가 아니다)다.
        String hostSolvedAt = submittedAt(host, hostAccepted);
        String guestSolvedAt = submittedAt(guest, guestAccepted);
        assertThat(Instant.parse(hostSolvedAt)).isEqualTo(startsAt.plusSeconds(60));
        assertThat(Instant.parse(guestSolvedAt)).isEqualTo(startsAt.plusSeconds(50));
        Map<String, Object> hostStanding = participant(host, true, 0, 1, hostSolvedAt, 240);
        Map<String, Object> guestStanding = participant(guest, false, 1, 0, guestSolvedAt, 350);
        Map<String, Object> finished = Map.of(
                "type", "BATTLE_FINISHED", "battleId", (int) battleId, "status", "FINISHED",
                "winnerUserId", (int) host.userId(), "finishReason", "BOTH_SOLVED",
                "participants", List.of(hostStanding, guestStanding));
        assertThat(host.topic().received("BATTLE_FINISHED")).containsExactly(finished);
        assertThat(guest.topic().received("BATTLE_FINISHED")).containsExactly(finished);

        // 탭마다 받은 소식의 순서. 대결 토픽의 소식은 두 탭이 같은 순서로 받는다(상대는 들어온 뒤부터 받는다).
        List<String> afterJoin = List.of(
                "PLAYER_READY", "PLAYER_READY", "BATTLE_STARTED",
                "OPPONENT_SUBMITTED", "OPPONENT_SUBMITTED", "OPPONENT_SUBMITTED", "OPPONENT_SUBMITTED",
                "HINT_USED",
                "OPPONENT_SUBMITTED", "OPPONENT_SUBMITTED", "OPPONENT_SUBMITTED", "OPPONENT_SUBMITTED",
                "BATTLE_FINISHED");
        assertThat(host.topic().received()).extracting(message -> message.get("type"))
                .containsExactlyElementsOf(concat("PLAYER_JOINED", afterJoin));
        assertThat(guest.topic().received()).extracting(message -> message.get("type"))
                .containsExactlyElementsOf(afterJoin);
        // 제출 소식은 판정만 담는다. 실패한 테스트, 실행 시간, 설명은 담지 않는다. 낸 사람의 탭도 같은 것을 받는다.
        assertThat(guest.topic().received("OPPONENT_SUBMITTED"))
                .allSatisfy(message -> assertThat(message).containsOnlyKeys(
                        "type", "battleId", "userId", "submissionId", "submittedAt", "status", "verdict"))
                .extracting(message -> message.get("userId"), message -> message.get("submissionId"),
                        message -> message.get("status"), message -> message.get("verdict"))
                .containsExactly(
                        tuple((int) host.userId(), (int) hostCompileError, "PENDING", null),
                        tuple((int) host.userId(), (int) hostCompileError, "DONE", "CE"),
                        tuple((int) guest.userId(), (int) guestWrong, "PENDING", null),
                        tuple((int) guest.userId(), (int) guestWrong, "DONE", "WA"),
                        tuple((int) guest.userId(), (int) guestAccepted, "PENDING", null),
                        tuple((int) guest.userId(), (int) guestAccepted, "DONE", "AC"),
                        tuple((int) host.userId(), (int) hostAccepted, "PENDING", null),
                        tuple((int) host.userId(), (int) hostAccepted, "DONE", "AC"));
        assertThat(host.topic().received("OPPONENT_SUBMITTED"))
                .isEqualTo(guest.topic().received("OPPONENT_SUBMITTED"));
        // 자세한 채점 결과는 낸 사람의 탭에만 갔다.
        assertThat(host.results().received()).extracting(message -> message.get("submissionId"))
                .containsExactly((int) hostCompileError, (int) hostAccepted);
        assertThat(guest.results().received()).extracting(message -> message.get("submissionId"))
                .containsExactly((int) guestWrong, (int) guestAccepted);

        // 새로고침하면(GET) 소식으로 만든 화면과 같은 결과가 나온다. 각 탭은 자기를 me로, 상대를 opponent로 본다.
        Map<String, Object> hostView = host.get(battle).json();
        assertThat(hostView).containsEntry("status", "FINISHED");
        assertThat(map(hostView, "result")).containsOnlyKeys("winnerUserId", "finishReason", "finishedAt")
                .containsEntry("winnerUserId", (int) host.userId())
                .containsEntry("finishReason", "BOTH_SOLVED");
        assertThat(Instant.parse((String) map(hostView, "result").get("finishedAt"))).isEqualTo(startsAt.plusSeconds(60));
        assertThat(map(hostView, "me")).isEqualTo(hostStanding);
        assertThat(map(hostView, "opponent")).isEqualTo(guestStanding);
        assertThat(list(hostView, "mySubmissions"))
                .extracting(submission -> submission.get("id"), submission -> submission.get("verdict"))
                .containsExactly(
                        tuple((int) hostCompileError, "CE"),
                        tuple((int) hostAccepted, "AC"));
        assertThat(list(hostView, "opponentSubmissions"))
                .allSatisfy(submission -> assertThat(submission).containsOnlyKeys("id", "submittedAt", "status", "verdict"))
                .extracting(submission -> submission.get("id"), submission -> submission.get("verdict"))
                .containsExactly(
                        tuple((int) guestWrong, "WA"),
                        tuple((int) guestAccepted, "AC"));
        assertThat(list(hostView, "myHints"))
                .containsExactly(Map.of("level", 1, "text", firstHint, "penaltySeconds", 180, "ai", false));

        Map<String, Object> guestView = guest.get(battle).json();
        assertThat(guestView).containsEntry("result", hostView.get("result"));
        assertThat(map(guestView, "me")).isEqualTo(guestStanding);
        assertThat(map(guestView, "opponent")).isEqualTo(hostStanding);
        assertThat(list(guestView, "mySubmissions"))
                .allSatisfy(submission -> assertThat(submission).containsOnlyKeys(
                        "id", "submittedAt", "status", "verdict", "failedCase", "timeMs"))
                .extracting(submission -> submission.get("id"), submission -> submission.get("verdict"),
                        submission -> submission.get("failedCase"), submission -> submission.get("timeMs"))
                .containsExactly(
                        tuple((int) guestWrong, "WA", "03", 12),
                        tuple((int) guestAccepted, "AC", null, 3));
        assertThat(list(guestView, "myHints")).isEmpty();

        // 대결 제출도 낸 사람은 GET /api/submissions/{id}로 코드와 설명까지 본다(새로고침한 탭이 컴파일 에러를 다시 보여 줄 때).
        // 상대의 제출은 볼 수 없다. 연습 화면의 제출 목록에는 대결 제출이 섞이지 않는다.
        assertThat(host.get("/api/submissions/" + hostCompileError).json()).containsEntry("message", COMPILE_ERROR);
        assertThat(guest.get("/api/submissions/" + hostCompileError).status()).isEqualTo(404);
        assertThat(host.get("/api/submissions?problemSlug=" + SLUG).body()).isEqualTo("[]");

        // 끝난 대결은 "한 사람에 하나"인 끝나지 않은 대결에 들지 않는다. 바로 다음 판의 방을 만들 수 있다.
        assertThat(guest.post("/api/battles", Map.of("problemSlug", SLUG)).status()).isEqualTo(201);
    }

    /** 시계를 시작 시각에서 seconds초 뒤로 돌린다. */
    private void at(Instant startsAt, int seconds) {
        clock.advanceTo(startsAt.plusSeconds(seconds));
    }

    /** FakeWorker가 이 판정으로 채점할 코드를 tab에서 낸다. 202와 제출 id를 돌려준다. */
    private long submit(Tab tab, long battleId, String label, Verdict verdict, @Nullable String failedCase,
            @Nullable Integer timeMs, @Nullable String message) throws Exception {
        String code = FakeWorker.uniqueCode(label);
        fakeWorker.willFinish(code, verdict, failedCase, timeMs, message);
        Response response = tab.post("/api/battles/" + battleId + "/submissions", Map.of("code", code));
        assertThat(response.status()).isEqualTo(202);
        assertThat(response.json()).containsEntry("status", "PENDING");
        return idOf(response.json());
    }

    /**
     * submitter가 낸 제출의 채점이 끝나 두 탭에 알려질 때까지 기다린다. 두 탭 모두 대결 토픽으로 "제출했다"(PENDING)와
     * "판정"(DONE)을 받고, 자세한 결과(SUBMISSION_RESULT)는 낸 사람의 탭만 받는다. 그 자세한 결과를 돌려준다.
     */
    private Map<String, Object> awaitJudged(Tab submitter, Tab other, long submissionId) {
        for (Tab tab : List.of(submitter, other)) {
            await().atMost(TIMEOUT).until(() -> tab.topic().received("OPPONENT_SUBMITTED").stream()
                    .anyMatch(message -> isAbout(message, submissionId) && "DONE".equals(message.get("status"))));
        }
        Map<String, Object> result = await().atMost(TIMEOUT).until(
                () -> submitter.results().received().stream().filter(message -> isAbout(message, submissionId))
                        .findFirst().orElse(null),
                message -> message != null);
        assertThat(other.results().received()).noneMatch(message -> isAbout(message, submissionId));
        return result;
    }

    private static boolean isAbout(Map<String, Object> message, long submissionId) {
        return message.get("submissionId") instanceof Number id && id.longValue() == submissionId;
    }

    /** SUBMISSION_RESULT 소식의 JSON 그대로. 값이 null인 필드도 빠지지 않고 들어 있다. */
    private static Map<String, Object> submissionResult(long battleId, long submissionId, String verdict,
            @Nullable String failedCase, @Nullable Integer timeMs, @Nullable String message) {
        Map<String, Object> expected = new HashMap<>();
        expected.put("type", "SUBMISSION_RESULT");
        expected.put("battleId", (int) battleId);
        expected.put("submissionId", (int) submissionId);
        expected.put("status", "DONE");
        expected.put("verdict", verdict);
        expected.put("failedCase", failedCase);
        expected.put("timeMs", timeMs);
        expected.put("message", message);
        return expected;
    }

    /** 대결이 끝났을 때 한 사람의 성적(BattleParticipant의 JSON 그대로). 둘 다 준비했고 맞혔다. */
    private static Map<String, Object> participant(
            Tab tab, boolean host, int wrongCount, int hintsUsed, String solvedAt, int scoreSeconds) {
        Map<String, Object> expected = new HashMap<>();
        expected.put("userId", (int) tab.userId());
        expected.put("nickname", tab.nickname());
        expected.put("host", host);
        expected.put("ready", true);
        expected.put("wrongCount", wrongCount);
        expected.put("hintsUsed", hintsUsed);
        expected.put("aiHintUsed", false);
        expected.put("solved", true);
        expected.put("solvedAt", solvedAt);
        expected.put("scoreSeconds", scoreSeconds);
        return expected;
    }

    /** tab이 받은 "제출했다" 소식에 적힌 그 제출의 제출 시각. */
    private static String submittedAt(Tab tab, long submissionId) {
        return tab.topic().received("OPPONENT_SUBMITTED").stream()
                .filter(message -> isAbout(message, submissionId))
                .map(message -> (String) message.get("submittedAt"))
                .findFirst()
                .orElseThrow();
    }

    private static List<String> concat(String first, List<String> rest) {
        return Stream.concat(Stream.of(first), rest.stream()).toList();
    }

    /** 새 닉네임으로 로그인한 탭. 닉네임은 다른 테스트와 겹치지 않게 뒤에 무작위 글자를 붙인다(20자 이하). */
    private Tab logIn(String label) throws Exception {
        String nickname = label + "_" + UUID.randomUUID().toString().substring(0, 8);
        Response response = send("POST", "/api/auth/login", null, Map.of("nickname", nickname));
        assertThat(response.status()).isEqualTo(200);
        Map<String, Object> user = map(response.json(), "user");
        assertThat(user).containsEntry("nickname", nickname);
        return new Tab(((Number) user.get("id")).longValue(), nickname, (String) response.json().get("token"));
    }

    private Response send(String method, String path, @Nullable String token, @Nullable Object body)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (body == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .method(method, HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(body)));
        }
        HttpResponse<String> response = httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(), response.body());
    }

    /** 서버 쪽에서 대결 토픽으로 표시용 소식을 보낸다. 구독이 등록됐는지 확인하는 데만 쓴다(StompTestClient). */
    private void probeBattle(long battleId) {
        messagingTemplate.convertAndSend("/topic/battles/" + battleId, new StompTestClient.Probe());
    }

    private void probeUser(long userId) {
        messagingTemplate.convertAndSendToUser(String.valueOf(userId), "/queue/submissions", new StompTestClient.Probe());
    }

    /** HTTP 응답. 본문은 받은 글자 그대로 두고, JSON 객체로 읽을 때는 {@link #json}을 쓴다. */
    private final class Response {

        private final int status;
        private final String body;

        private Response(int status, String body) {
            this.status = status;
            this.body = body;
        }

        int status() {
            return status;
        }

        String body() {
            return body;
        }

        Map<String, Object> json() {
            return jsonMapper.readValue(body, new TypeReference<>() {
            });
        }
    }

    /**
     * 브라우저 탭 하나. 로그인 정보는 탭마다 따로라서(sessionStorage) 탭마다 토큰이 다르다. 대결 화면에 들어가면 STOMP로
     * 연결해 대결 토픽과 내 제출 결과 큐를 구독한다.
     */
    private final class Tab {

        private final long userId;
        private final String nickname;
        private final String token;
        private @Nullable Subscription topic;
        private @Nullable Subscription results;

        private Tab(long userId, String nickname, String token) {
            this.userId = userId;
            this.nickname = nickname;
            this.token = token;
        }

        long userId() {
            return userId;
        }

        String nickname() {
            return nickname;
        }

        /** /topic/battles/{id}의 소식. */
        Subscription topic() {
            return Objects.requireNonNull(topic, "Open the room first");
        }

        /** /user/queue/submissions의 소식(내 제출의 채점 결과). */
        Subscription results() {
            return Objects.requireNonNull(results, "Open the room first");
        }

        /**
         * 대결 화면을 연다. 계약대로 화면(BattleView)을 GET으로 먼저 받은 뒤 연결하고 구독한다. 구독이 서버에 등록될
         * 때까지 기다린 뒤 받은 화면을 돌려준다.
         */
        Map<String, Object> openRoom(long battleId) throws Exception {
            Response view = get("/api/battles/" + battleId);
            assertThat(view.status()).isEqualTo(200);
            Connection connection = stomp.connect("Bearer " + token);
            Subscription battleTopic = connection.subscribe("/topic/battles/" + battleId);
            Subscription myResults = connection.subscribe("/user/queue/submissions");
            battleTopic.awaitReady(() -> probeBattle(battleId));
            myResults.awaitReady(() -> probeUser(userId));
            topic = battleTopic;
            results = myResults;
            return view.json();
        }

        Response get(String path) throws IOException, InterruptedException {
            return send("GET", path, token, null);
        }

        Response post(String path, @Nullable Object body) throws IOException, InterruptedException {
            return send("POST", path, token, body);
        }
    }
}
