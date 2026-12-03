package com.codingbattle.api.battle;

import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codingbattle.api.TestClock;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserService;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * 대결 API를 MockMvc로 부르는 테스트 도우미. 응답 JSON은 Map으로 읽는다(서버의 레코드가 아니라 화면이 받는 JSON 그대로를
 * 본다).
 *
 * <p>통합 테스트는 DB를 함께 쓰고, 한 사람은 끝나지 않은 대결에 하나만 들어갈 수 있다. 그래서 테스트마다 새 닉네임의
 * 사용자를 만든다({@link #newPlayer}).
 */
final class BattleClient {

    static final Duration TIMEOUT = Duration.ofSeconds(10);

    private static final AtomicInteger PLAYER_SEQUENCE = new AtomicInteger();

    private final MockMvc mockMvc;
    private final JsonMapper jsonMapper;
    private final UserService userService;
    private final JwtTokenService jwtTokenService;
    private final TestClock clock;

    BattleClient(MockMvc mockMvc, JsonMapper jsonMapper, UserService userService, JwtTokenService jwtTokenService,
            TestClock clock) {
        this.mockMvc = mockMvc;
        this.jsonMapper = jsonMapper;
        this.userService = userService;
        this.jwtTokenService = jwtTokenService;
        this.clock = clock;
    }

    /** 새 사용자와 그 토큰. label은 로그에서 알아보기 위한 것이다(10자 이하). */
    Player newPlayer(String label) {
        String nickname = label + "_" + Integer.toString(PLAYER_SEQUENCE.incrementAndGet(), 36);
        User user = userService.findOrCreate(nickname);
        return new Player(user.getId(), user.getNickname(), jwtTokenService.issue(user).getTokenValue());
    }

    ResultActions create(Player player, @Nullable String problemSlug) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("problemSlug", problemSlug);
        return postJson(player, "/api/battles", jsonMapper.writeValueAsString(body));
    }

    /** 방을 만들고(201) 대결 화면을 돌려준다. */
    Map<String, Object> createOk(Player player, @Nullable String problemSlug) throws Exception {
        return read(create(player, problemSlug).andExpect(status().isCreated()).andReturn());
    }

    ResultActions join(Player player, String inviteCode) throws Exception {
        return postJson(player, "/api/battles/join", jsonMapper.writeValueAsString(Map.of("inviteCode", inviteCode)));
    }

    Map<String, Object> joinOk(Player player, String inviteCode) throws Exception {
        return read(join(player, inviteCode).andExpect(status().isOk()).andReturn());
    }

    ResultActions view(Player player, long battleId) throws Exception {
        return mockMvc.perform(get("/api/battles/{id}", battleId).header(HttpHeaders.AUTHORIZATION, player.bearer()));
    }

    Map<String, Object> viewOk(Player player, long battleId) throws Exception {
        return read(view(player, battleId).andExpect(status().isOk()).andReturn());
    }

    ResultActions ready(Player player, long battleId) throws Exception {
        return mockMvc.perform(post("/api/battles/{id}/ready", battleId).header(HttpHeaders.AUTHORIZATION, player.bearer()));
    }

    Map<String, Object> readyOk(Player player, long battleId) throws Exception {
        return read(ready(player, battleId).andExpect(status().isOk()).andReturn());
    }

    ResultActions submit(Player player, long battleId, String code) throws Exception {
        return postJson(player, "/api/battles/" + battleId + "/submissions",
                jsonMapper.writeValueAsString(Map.of("code", code)));
    }

    /** 대결 제출(202)의 id. */
    long submitOk(Player player, long battleId, String code) throws Exception {
        return idOf(read(submit(player, battleId, code).andExpect(status().isAccepted()).andReturn()));
    }

    ResultActions hint(Player player, long battleId) throws Exception {
        return mockMvc.perform(post("/api/battles/{id}/hints", battleId).header(HttpHeaders.AUTHORIZATION, player.bearer()));
    }

    Map<String, Object> hintOk(Player player, long battleId) throws Exception {
        return read(hint(player, battleId).andExpect(status().isOk()).andReturn());
    }

    /** AI 힌트 요청. 편집기의 코드(code)를 함께 보낸다. AI(테스트에서는 FakeAiHintClient)가 답할 때까지 돌아오지 않는다. */
    ResultActions aiHint(Player player, long battleId, String code) throws Exception {
        return postJson(player, "/api/battles/" + battleId + "/ai-hint", jsonMapper.writeValueAsString(Map.of("code", code)));
    }

    Map<String, Object> aiHintOk(Player player, long battleId, String code) throws Exception {
        return read(aiHint(player, battleId, code).andExpect(status().isOk()).andReturn());
    }

    ResultActions leave(Player player, long battleId) throws Exception {
        return mockMvc.perform(post("/api/battles/{id}/leave", battleId).header(HttpHeaders.AUTHORIZATION, player.bearer()));
    }

    Map<String, Object> leaveOk(Player player, long battleId) throws Exception {
        return read(leave(player, battleId).andExpect(status().isOk()).andReturn());
    }

    ResultActions forfeit(Player player, long battleId) throws Exception {
        return mockMvc.perform(
                post("/api/battles/{id}/forfeit", battleId).header(HttpHeaders.AUTHORIZATION, player.bearer()));
    }

    Map<String, Object> forfeitOk(Player player, long battleId) throws Exception {
        return read(forfeit(player, battleId).andExpect(status().isOk()).andReturn());
    }

    /**
     * host가 방을 만들고 guest가 들어와 둘 다 준비한 대결의 id. 시계는 돌리지 않으므로 아직 카운트다운 중이다
     * ({@link #startAndSkipCountdown}).
     */
    long start(Player host, Player guest, String problemSlug) throws Exception {
        Map<String, Object> created = createOk(host, problemSlug);
        long battleId = idOf(created);
        joinOk(guest, (String) created.get("inviteCode"));
        readyOk(host, battleId);
        readyOk(guest, battleId);
        return battleId;
    }

    /** {@link #start}한 뒤 시계를 시작 시각까지 돌린 대결의 id. 이제 제출할 수 있다. 시작 시각에서 흐른 시간은 0초다. */
    long startAndSkipCountdown(Player host, Player guest, String problemSlug) throws Exception {
        long battleId = start(host, guest, problemSlug);
        clock.advanceTo(Instant.parse((String) viewOk(host, battleId).get("startsAt")));
        return battleId;
    }

    /** 대결 화면이 condition을 만족할 때까지 기다린다(스케줄러와 채점은 따로 돌므로). */
    Map<String, Object> awaitView(Player player, long battleId, Predicate<Map<String, Object>> condition) {
        return await().atMost(TIMEOUT).until(() -> viewOk(player, battleId), condition);
    }

    /** 대결이 status가 될 때까지 기다린다. */
    Map<String, Object> awaitStatus(Player player, long battleId, String status) {
        return awaitView(player, battleId, view -> status.equals(view.get("status")));
    }

    /** 이 제출의 채점이 끝날(DONE) 때까지 기다린다. */
    Map<String, Object> awaitJudged(Player player, long battleId, long submissionId) {
        return awaitView(player, battleId, view -> mySubmission(view, submissionId)
                .map(submission -> "DONE".equals(submission.get("status"))).orElse(false));
    }

    private ResultActions postJson(Player player, String path, String body) throws Exception {
        return mockMvc.perform(post(path)
                .header(HttpHeaders.AUTHORIZATION, player.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    static Optional<Map<String, Object>> mySubmission(Map<String, Object> view, long submissionId) {
        List<Map<String, Object>> submissions = list(view, "mySubmissions");
        return submissions.stream().filter(submission -> idOf(submission) == submissionId).findFirst();
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Map<String, Object> body, String key) {
        return (Map<String, Object>) body.get(key);
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Map<String, Object> body, String key) {
        return (List<Map<String, Object>>) body.get(key);
    }

    static long idOf(Map<String, Object> body) {
        return ((Number) body.get("id")).longValue();
    }

    static long longOf(Map<String, Object> body, String key) {
        return ((Number) body.get(key)).longValue();
    }

    static <T> T read(MvcResult result) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$");
    }

    /**
     * 테스트용 사용자.
     *
     * @param token 이 사용자의 JWT
     */
    record Player(long id, String nickname, String token) {

        String bearer() {
            return "Bearer " + token;
        }
    }
}
