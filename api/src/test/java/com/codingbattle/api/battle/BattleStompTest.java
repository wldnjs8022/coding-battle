package com.codingbattle.api.battle;

import static com.codingbattle.api.battle.BattleClient.idOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.awaitility.Awaitility.await;

import com.codingbattle.api.BattleMessages;
import com.codingbattle.api.FakeWorker;
import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.TestClock;
import com.codingbattle.api.auth.JwtProperties;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.battle.BattleClient.Player;
import com.codingbattle.api.battle.StompTestClient.Connection;
import com.codingbattle.api.battle.StompTestClient.Subscription;
import com.codingbattle.api.user.UserService;
import com.codingbattle.common.judge.Verdict;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * 브라우저 대신 진짜 STOMP 클라이언트로 /ws에 붙어 본다. CONNECT의 토큰 확인, SUBSCRIBE의 권한과 연결마다의 구독 수, SEND
 * 막기, 그리고 대결 소식이 맞는 사람에게만 가는지. 서버는 임의의 포트에 실제로 떠 있다(@IntegrationTest).
 */
@IntegrationTest
class BattleStompTest {

    private static final String SLUG = "sum-two";

    @LocalServerPort
    int port;

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    UserService userService;

    @Autowired
    JwtTokenService jwtTokenService;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    JwtProperties jwtProperties;

    @Autowired
    TestClock clock;

    @Autowired
    FakeWorker fakeWorker;

    @Autowired
    BattleMessages messages;

    @Autowired
    SimpMessagingTemplate messagingTemplate;

    private BattleClient client;
    private StompTestClient stomp;

    @BeforeEach
    void setUp() {
        client = new BattleClient(mockMvc, jsonMapper, userService, jwtTokenService, clock);
        stomp = new StompTestClient(port, jsonMapper);
    }

    @AfterEach
    void disconnect() {
        stomp.disconnectAll();
    }

    @Test
    void connectWithoutATokenIsRejected() {
        Connection connection = stomp.connect(null);

        assertThat(connection.awaitRejection()).isEqualTo("로그인이 필요해요.");
        assertThat(connection.sessionFuture()).isCompletedExceptionally();
    }

    @Test
    void connectWithABadTokenIsRejected() {
        Player player = client.newPlayer("badtoken");
        String otherSecretToken = NimbusJwtEncoder
                .withSecretKey(new SecretKeySpec(
                        "another-secret-that-is-at-least-32-bytes-long".getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
                .algorithm(MacAlgorithm.HS256)
                .build()
                .encode(JwtEncoderParameters.from(claims(player, Instant.now())))
                .getTokenValue();
        Instant thirteenHoursAgo = Instant.now().minus(Duration.ofHours(13));
        String expiredToken = jwtEncoder.encode(JwtEncoderParameters.from(claims(player, thirteenHoursAgo))).getTokenValue();

        for (String authorization : List.of(
                "Bearer not-a-jwt", "Basic " + player.token(), "Bearer " + otherSecretToken, "Bearer " + expiredToken)) {
            Connection connection = stomp.connect(authorization);
            assertThat(connection.awaitRejection()).as(authorization).isEqualTo("로그인이 필요해요.");
        }
    }

    @Test
    void theHandshakeNeedsNoTokenButMustComeFromTheSameOrigin() throws Exception {
        Player player = client.newPlayer("origin");

        // 핸드셰이크(HTTP 요청)에는 토큰이 없어도 된다. 토큰은 CONNECT 프레임으로 받는다. 같은 출처면 연결된다.
        assertThat(stomp.connect(player.bearer(), "http://127.0.0.1:" + port).session().isConnected()).isTrue();
        assertThat(stomp.connect(player.bearer()).session().isConnected()).isTrue();

        // 다른 출처의 페이지가 연결하려 하면 핸드셰이크에서 거절한다(403). STOMP까지 가지 않으므로 ERROR 프레임도 없다.
        Connection foreign = stomp.connect(player.bearer(), "http://evil.example");
        await().atMost(BattleClient.TIMEOUT).until(() -> foreign.sessionFuture().isDone());
        assertThat(foreign.sessionFuture()).isCompletedExceptionally();
        assertThat(foreign.errors()).isEmpty();
    }

    @Test
    void onlyParticipantsCanSubscribeToABattle() throws Exception {
        Player host = client.newPlayer("host");
        long battleId = idOf(client.createOk(host, SLUG));
        String topic = "/topic/battles/" + battleId;

        Connection stranger = stomp.connect(client.newPlayer("stranger").bearer());
        stranger.subscribe(topic);
        assertThat(stranger.awaitRejection()).isEqualTo("대결을 찾을 수 없어요.");

        Subscription participant = stomp.connect(host.bearer()).subscribe(topic);
        participant.awaitReady(() -> probeBattle(battleId));
    }

    @Test
    void destinationsOtherThanTheTwoAreRejected() throws Exception {
        Player player = client.newPlayer("explorer");
        for (String destination : List.of(
                "/topic/battles", "/topic/battles/abc", "/topic/anything", "/queue/submissions",
                "/user/" + player.id() + "/queue/submissions", "/user/queue/other")) {
            Connection connection = stomp.connect(player.bearer());
            connection.subscribe(destination);
            assertThat(connection.awaitRejection()).as(destination).isEqualTo("구독할 수 없는 주소예요: " + destination);
        }
    }

    /**
     * 한 연결에서 받는 SUBSCRIBE는 여덟 번까지다(웹은 두 번이면 된다). 막지 않으면 연결 하나가 같은 주소를 몇만 번 구독해
     * 브로커를 붙잡아 둘 수 있다(StompAuthorizationInterceptor의 설명).
     */
    @Test
    void aConnectionCanSubscribeOnlyEightTimes() throws Exception {
        Player host = client.newPlayer("greedy");
        long battleId = idOf(client.createOk(host, SLUG));
        Connection connection = stomp.connect(host.bearer());

        // 아홉 번을 잇달아 보낸다. 서버는 받은 차례대로 세므로(인터셉터의 preSend는 이 연결의 프레임을 받는 스레드에서
        // 차례로 돈다) 앞의 여덟 번은 받아들이고 아홉 번째를 거절한다. 거절 문장이 "8번까지"라는 것이 곧 앞의 여덟 번이
        // 받아들여졌다는 뜻이다. 표시용 소식으로 구독이 등록됐는지 먼저 확인하지 않는 까닭: 서버가 이 연결로 MESSAGE를
        // 쓰는 도중에 거절하면 ERROR 프레임이 보내지기 전에 연결이 닫혀, ERROR 없이 끊길 수 있다(연결은 어느 쪽이든 닫힌다).
        for (int i = 0; i < 8; i++) {
            connection.subscribe("/user/queue/submissions");
        }
        // 아홉 번째는 구독할 수 있는 주소(참가자인 대결의 토픽)라도 거절하고 연결을 닫는다.
        connection.subscribe("/topic/battles/" + battleId);
        assertThat(connection.awaitRejection()).isEqualTo("한 연결에서는 8번까지 구독할 수 있어요.");

        // 새 연결은 처음부터 센다.
        stomp.connect(host.bearer()).subscribe("/topic/battles/" + battleId).awaitReady(() -> probeBattle(battleId));
    }

    @Test
    void clientsCannotSendMessagesToOthers() throws Exception {
        Player host = client.newPlayer("forger");
        Player guest = client.newPlayer("victim");
        Map<String, Object> created = client.createOk(host, SLUG);
        long battleId = idOf(created);
        client.joinOk(guest, (String) created.get("inviteCode"));
        Subscription victim = stomp.connect(guest.bearer()).subscribe("/topic/battles/" + battleId);
        victim.awaitReady(() -> probeBattle(battleId));

        // 참가자라도 브로커로 직접 보내지 못한다. 막지 않으면 가짜 종료 소식이 상대에게 그대로 간다.
        Connection forger = stomp.connect(host.bearer());
        StompHeaders headers = new StompHeaders();
        headers.setDestination("/topic/battles/" + battleId);
        forger.session().send(headers, "{\"type\": \"BATTLE_FINISHED\", \"winnerUserId\": %d}".formatted(host.id())
                .getBytes(StandardCharsets.UTF_8));

        assertThat(forger.awaitRejection()).isEqualTo("서버로는 메시지를 보낼 수 없어요. 요청은 REST로 보내 주세요.");
        await().during(Duration.ofMillis(500)).atMost(BattleClient.TIMEOUT).until(() -> victim.received().isEmpty());
        assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).isEmpty();
    }

    @Test
    void eachEventReachesTheRightPeople() throws Exception {
        Player host = client.newPlayer("host");
        Player guest = client.newPlayer("guest");
        Map<String, Object> created = client.createOk(host, SLUG);
        long battleId = idOf(created);
        String topic = "/topic/battles/" + battleId;

        // 브라우저처럼 화면을 먼저 받고(GET은 createOk의 응답으로 대신한다) 구독한다.
        Connection hostConnection = stomp.connect(host.bearer());
        Subscription hostTopic = hostConnection.subscribe(topic);
        Subscription hostResults = hostConnection.subscribe("/user/queue/submissions");
        hostTopic.awaitReady(() -> probeBattle(battleId));
        hostResults.awaitReady(() -> probeUser(host.id()));

        client.joinOk(guest, (String) created.get("inviteCode"));
        hostTopic.awaitReceived("PLAYER_JOINED", 1);
        // guest는 참가자가 된 뒤에야 구독할 수 있다. 들어오기 전의 소식은 GET으로 받은 화면에 이미 들어 있다.
        Connection guestConnection = stomp.connect(guest.bearer());
        Subscription guestTopic = guestConnection.subscribe(topic);
        Subscription guestResults = guestConnection.subscribe("/user/queue/submissions");
        guestTopic.awaitReady(() -> probeBattle(battleId));
        guestResults.awaitReady(() -> probeUser(guest.id()));

        client.readyOk(host, battleId);
        Map<String, Object> started = client.readyOk(guest, battleId);
        assertThat(guestTopic.awaitReceived("BATTLE_STARTED", 1)).singleElement().satisfies(message -> assertThat(message)
                .containsEntry("startsAt", started.get("startsAt"))
                .containsEntry("endsAt", started.get("endsAt"))
                .containsEntry("problemSlug", SLUG));

        clock.advanceTo(Instant.parse((String) started.get("startsAt")));
        String code = FakeWorker.uniqueCode("stomp-wrong");
        fakeWorker.willFinish(code, Verdict.WA, "04", 21, "4번 테스트의 출력이 달라요.");
        long submissionId = client.submitOk(host, battleId, code);

        // 채점 결과의 자세한 내용은 낸 사람에게만 간다.
        assertThat(hostResults.awaitReceived("SUBMISSION_RESULT", 1)).singleElement().satisfies(message -> assertThat(message)
                .containsEntry("submissionId", (int) submissionId)
                .containsEntry("verdict", "WA")
                .containsEntry("failedCase", "04")
                .containsEntry("timeMs", 21)
                .containsEntry("message", "4번 테스트의 출력이 달라요."));
        // 제출과 판정은 두 사람 모두 토픽으로 받는다(낸 사람도 받는다).
        assertThat(guestTopic.awaitReceived("OPPONENT_SUBMITTED", 2))
                .extracting(message -> message.get("status"), message -> message.get("verdict"))
                .containsExactly(tuple("PENDING", null),
                        tuple("DONE", "WA"));
        hostTopic.awaitReceived("OPPONENT_SUBMITTED", 2);

        client.forfeitOk(host, battleId);
        hostTopic.awaitReceived("BATTLE_FINISHED", 1);
        assertThat(guestTopic.awaitReceived("BATTLE_FINISHED", 1)).singleElement().satisfies(message -> assertThat(message)
                .containsEntry("status", "FINISHED")
                .containsEntry("winnerUserId", (int) guest.id())
                .containsEntry("finishReason", "FORFEIT"));

        // 순서도 보낸 그대로다. guest의 결과 큐에는 아무것도 오지 않았다.
        assertThat(hostTopic.received()).extracting(message -> message.get("type")).containsExactly(
                "PLAYER_JOINED", "PLAYER_READY", "PLAYER_READY", "BATTLE_STARTED",
                "OPPONENT_SUBMITTED", "OPPONENT_SUBMITTED", "BATTLE_FINISHED");
        assertThat(guestTopic.received()).extracting(message -> message.get("type")).containsExactly(
                "PLAYER_READY", "PLAYER_READY", "BATTLE_STARTED",
                "OPPONENT_SUBMITTED", "OPPONENT_SUBMITTED", "BATTLE_FINISHED");
        assertThat(guestResults.received()).isEmpty();
    }

    /** 서버 쪽에서 대결 토픽으로 표시용 소식을 보낸다. 구독이 등록됐는지 확인하는 데만 쓴다. */
    private void probeBattle(long battleId) {
        messagingTemplate.convertAndSend("/topic/battles/" + battleId, new StompTestClient.Probe());
    }

    /** 서버 쪽에서 userId의 결과 큐로 표시용 소식을 보낸다. */
    private void probeUser(long userId) {
        messagingTemplate.convertAndSendToUser(String.valueOf(userId), "/queue/submissions", new StompTestClient.Probe());
    }

    /** issuedAt에 발급해 12시간 뒤에 만료되는, 이 앱의 토큰과 같은 모양의 클레임. */
    private JwtClaimsSet claims(Player player, Instant issuedAt) {
        Instant issued = issuedAt.truncatedTo(ChronoUnit.SECONDS);
        return JwtClaimsSet.builder()
                .issuer(jwtProperties.issuer())
                .subject(String.valueOf(player.id()))
                .issuedAt(issued)
                .expiresAt(issued.plus(Duration.ofHours(12)))
                .build();
    }
}
