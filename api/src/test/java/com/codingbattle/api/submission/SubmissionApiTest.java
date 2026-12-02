package com.codingbattle.api.submission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codingbattle.api.FakeWorker;
import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.problem.Problem;
import com.codingbattle.api.problem.ProblemRepository;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserRepository;
import com.codingbattle.api.user.UserService;
import com.codingbattle.common.judge.JudgeRequestMessage;
import com.codingbattle.common.judge.Verdict;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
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
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * 제출 API의 계약(상태 코드, 응답 모양, 에러 문장)과, 채점 상태가 PENDING → JUDGING → DONE으로 바뀌는 모습을 HTTP로 확인한다.
 * 채점 요청은 진짜 아웃박스 릴레이와 RabbitMQ를 거쳐 FakeWorker에게 가고, 테스트가 결과를 정하거나 채점을 잠시 붙잡아 둔다.
 */
@IntegrationTest
class SubmissionApiTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final String SLUG = "sum-two";
    private static final String UTC_TIMESTAMP = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z";
    private static final String[] DETAIL_FIELDS = {
            "id", "problemSlug", "status", "verdict", "failedCase", "timeMs", "message", "code", "submittedAt", "judgedAt"};
    private static final String[] SUMMARY_FIELDS = {
            "id", "problemSlug", "status", "verdict", "failedCase", "timeMs", "submittedAt", "judgedAt"};

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    UserService userService;

    @Autowired
    UserRepository userRepository;

    @Autowired
    JwtTokenService jwtTokenService;

    @Autowired
    ProblemRepository problemRepository;

    @Autowired
    SubmissionRepository submissionRepository;

    @Autowired
    FakeWorker fakeWorker;

    private String token;

    /** 이 테스트가 붙잡아 둔 채점. 테스트가 중간에 실패해도 @AfterEach가 모두 풀어 준다. */
    private final List<CountDownLatch> holds = new ArrayList<>();

    /** 이 테스트가 API로 낸 제출. */
    private final List<Long> submittedIds = new ArrayList<>();

    @BeforeEach
    void logIn() {
        token = tokenOf("submitter");
    }

    /** 다음 테스트가 조용한 큐에서 시작하도록, 붙잡아 둔 채점을 풀고 이 테스트의 제출이 모두 끝나기를 기다린다. */
    @AfterEach
    void finishAllJudging() {
        holds.forEach(CountDownLatch::countDown);
        awaitAllDone(submittedIds);
    }

    @Test
    void submitAnswersAcceptedWithWhereToFindTheResult() throws Exception {
        MvcResult result = submit(token, SLUG, FakeWorker.uniqueCode("accepted"))
                .andExpect(status().isAccepted())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn();

        Map<String, Object> body = read(result);
        long id = idOf(body);
        submittedIds.add(id);
        assertThat(body).containsOnlyKeys("id", "status").containsEntry("status", "PENDING");
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo("/api/submissions/" + id);
    }

    @Test
    void statusGoesFromPendingToJudgingToDoneWithTheWorkersResult() throws Exception {
        // 워커가 요청을 받고도 JUDGING을 보내지 않게 붙잡아 두면 제출은 PENDING에 머문다.
        String code = FakeWorker.uniqueCode("lifecycle");
        CountDownLatch startJudging = hold();
        CountDownLatch finishJudging = hold();
        fakeWorker.holdBeforeJudging(code, startJudging);
        fakeWorker.holdBeforeDone(code, finishJudging);
        fakeWorker.willFinish(code, Verdict.WA, "03", 123, "3번 테스트의 출력이 달라요.");

        long id = submitAndGetId(SLUG, code);

        Map<String, Object> pending = getSubmission(token, id);
        assertThat(pending).containsOnlyKeys(DETAIL_FIELDS)
                .containsEntry("problemSlug", SLUG)
                .containsEntry("status", "PENDING")
                .containsEntry("verdict", null)
                .containsEntry("failedCase", null)
                .containsEntry("timeMs", null)
                .containsEntry("message", null)
                .containsEntry("code", code)
                .containsEntry("judgedAt", null);
        assertThat(idOf(pending)).isEqualTo(id);
        assertThat((String) pending.get("submittedAt")).matches(UTC_TIMESTAMP);

        // 워커가 JUDGING을 보내면 JUDGING이 되고, DONE을 보내기 전까지 결과는 아직 없다.
        startJudging.countDown();
        Map<String, Object> judging = awaitStatus(id, "JUDGING");
        assertThat(judging)
                .containsEntry("verdict", null)
                .containsEntry("timeMs", null)
                .containsEntry("judgedAt", null);

        finishJudging.countDown();
        Map<String, Object> done = awaitStatus(id, "DONE");
        assertThat(done).containsOnlyKeys(DETAIL_FIELDS)
                .containsEntry("verdict", "WA")
                .containsEntry("failedCase", "03")
                .containsEntry("timeMs", 123)
                .containsEntry("message", "3번 테스트의 출력이 달라요.")
                .containsEntry("code", code)
                .containsEntry("submittedAt", pending.get("submittedAt"));
        String judgedAt = (String) done.get("judgedAt");
        assertThat(judgedAt).matches(UTC_TIMESTAMP);
        assertThat(Instant.parse(judgedAt)).isAfterOrEqualTo(Instant.parse((String) done.get("submittedAt")));

        // 워커는 DB를 보지 않는다. 채점에 필요한 것(문제, 테스트셋 해시, 코드)을 모두 메시지로 받았다.
        String testsetHash = problemRepository.findBySlug(SLUG).orElseThrow().getTestsetHash();
        assertThat(fakeWorker.deliveries(code)).singleElement()
                .extracting(FakeWorker.Delivery::request)
                .isEqualTo(new JudgeRequestMessage(id, SLUG, testsetHash, code));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"code\": \"public class Main {}\"}",
            "{\"problemSlug\": null, \"code\": \"public class Main {}\"}",
            "{\"problemSlug\": \"\", \"code\": \"public class Main {}\"}",
            "{\"problemSlug\": \"  \", \"code\": \"public class Main {}\"}"})
    void problemSlugIsRequired(String body) throws Exception {
        expectBadRequest(postJson(token, body), "문제를 골라 주세요.");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"problemSlug\": \"sum-two\"}",
            "{\"problemSlug\": \"sum-two\", \"code\": null}",
            "{\"problemSlug\": \"sum-two\", \"code\": \"\"}",
            "{\"problemSlug\": \"sum-two\", \"code\": \" \\n\\t \"}"})
    void codeIsRequired(String body) throws Exception {
        expectBadRequest(postJson(token, body), "코드를 입력해 주세요.");
    }

    @Test
    void whenBothFieldsAreMissingTheProblemIsAskedForFirstEveryTime() throws Exception {
        // 검증기는 틀린 곳을 순서 없이 돌려줘서, 고르는 규칙이 없으면 같은 요청에도 두 문장이 번갈아 나간다.
        // 요청에 적힌 순서(problemSlug, code)대로 고른다. 한 번만 보내면 우연히 맞을 수 있어 여러 번 보낸다.
        for (int i = 0; i < 20; i++) {
            expectBadRequest(postJson(token, "{}"), "문제를 골라 주세요.");
        }
    }

    @Test
    void codeIsLimitedTo64KilobytesCountedInUtf8() throws Exception {
        // 한계에 딱 맞는 65,536바이트는 받는다.
        submitAndGetId(SLUG, "a".repeat(65_536));

        expectBadRequest(submit(token, SLUG, "a".repeat(65_537)), "코드는 64KB까지 제출할 수 있어요.");
        // 글자 수가 아니라 UTF-8 바이트 수로 센다. 한글은 한 글자에 3바이트라서 21,846자는 65,538바이트다.
        expectBadRequest(submit(token, SLUG, "가".repeat(21_846)), "코드는 64KB까지 제출할 수 있어요.");
    }

    @Test
    void submittingToAnUnknownProblemIsNotFound() throws Exception {
        expectProblemNotFound(submit(token, "no-such-problem", FakeWorker.uniqueCode("unknown-problem")));
    }

    @Test
    void submissionOfAnotherUserIsNotFound() throws Exception {
        long id = submitAndGetId(SLUG, FakeWorker.uniqueCode("someone-elses"));

        mockMvc.perform(get("/api/submissions/{id}", id).header(HttpHeaders.AUTHORIZATION, bearer(tokenOf("intruder"))))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value("Not Found"))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.code").value("SUBMISSION_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("제출을 찾을 수 없어요."))
                .andExpect(jsonPath("$.instance").value("/api/submissions/" + id));
        // 낸 사람은 볼 수 있다.
        assertThat(getSubmission(token, id)).containsEntry("problemSlug", SLUG);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "12a", "1.0", "99999999999999999999", "0", "-1"})
    void nonNumericOrUnknownIdIsSubmissionNotFound(String id) throws Exception {
        mockMvc.perform(get("/api/submissions/{id}", id).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SUBMISSION_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("제출을 찾을 수 없어요."));
    }

    @Test
    void listShowsOnlyMyRecentSubmissionsForTheProblemNewestFirst() throws Exception {
        User owner = userService.findOrCreate("list_owner");
        User other = userService.findOrCreate("list_other");
        Problem sumTwo = problemRepository.findBySlug("sum-two").orElseThrow();
        Problem maxNumber = problemRepository.findBySlug("max-number").orElseThrow();
        // 채점 요청(아웃박스)을 거치지 않게 DB에 바로 넣는다. 1초 간격으로 넣되 마지막 두 개는 제출 시각을 같게 한다.
        Instant base = Instant.now();
        List<Long> mine = new ArrayList<>();
        for (int i = 0; i <= 20; i++) {
            mine.add(insert(owner, sumTwo, base.plusSeconds(Math.min(i, 19))));
        }
        // id는 가장 크지만 제출 시각은 가장 이르다. id 순서로 정렬하면 맨 앞에 와서 틀린 정렬이 드러난다.
        long oldest = insert(owner, sumTwo, base.minus(Duration.ofHours(1)));
        long otherProblem = insert(owner, maxNumber, base.plusSeconds(60));
        long otherUsers = insert(other, sumTwo, base.plusSeconds(60));

        List<Map<String, Object>> items = list(tokenOf("list_owner"), "sum-two");

        // 최근 것부터 20개. 제출 시각이 같으면 나중에 들어온(id가 큰) 것이 먼저다. 가장 이른 둘(mine[0], oldest)은 빠진다.
        List<Long> expected = mine.reversed().subList(0, 20);
        assertThat(items).extracting(SubmissionApiTest::idOf).containsExactlyElementsOf(expected)
                .doesNotContain(oldest, otherProblem, otherUsers);
        // 목록에는 코드와 설명(message)이 없다.
        assertThat(items.getFirst()).containsOnlyKeys(SUMMARY_FIELDS)
                .containsEntry("problemSlug", "sum-two")
                .containsEntry("status", "PENDING")
                .containsEntry("verdict", null)
                .containsEntry("failedCase", null)
                .containsEntry("timeMs", null)
                .containsEntry("judgedAt", null);
        assertThat((String) items.getFirst().get("submittedAt")).matches(UTC_TIMESTAMP);

        assertThat(list(tokenOf("list_other"), "sum-two")).extracting(SubmissionApiTest::idOf).containsExactly(otherUsers);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "  ")
    void listNeedsAProblem(String problemSlug) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/submissions").header(HttpHeaders.AUTHORIZATION, bearer(token));
        if (problemSlug != null) {
            request.param("problemSlug", problemSlug);
        }
        expectBadRequest(mockMvc.perform(request), "문제를 골라 주세요.");
    }

    @Test
    void listOfAnUnknownProblemIsNotFound() throws Exception {
        expectProblemNotFound(mockMvc.perform(get("/api/submissions")
                .param("problemSlug", "no-such-problem")
                .header(HttpHeaders.AUTHORIZATION, bearer(token))));
    }

    @Test
    void submittingWithTheTokenOfADeletedUserAsksToLogInAgain() throws Exception {
        // 서명이 맞는 토큰이라도 그사이 DB를 초기화해서 사용자가 없을 수 있다. 웹 화면은 401을 받으면 다시 로그인하게 한다.
        User deleted = userService.findOrCreate("deleted_submitter");
        String staleToken = jwtTokenService.issue(deleted).getTokenValue();
        userRepository.delete(deleted);

        expectUnauthorized(submit(staleToken, SLUG, FakeWorker.uniqueCode("deleted-user")));
    }

    @Test
    void everyEndpointNeedsAToken() throws Exception {
        expectUnauthorized(mockMvc.perform(post("/api/submissions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"problemSlug\": \"sum-two\", \"code\": \"public class Main {}\"}")));
        expectUnauthorized(mockMvc.perform(get("/api/submissions/1")));
        expectUnauthorized(mockMvc.perform(get("/api/submissions").param("problemSlug", SLUG)));
    }

    private CountDownLatch hold() {
        CountDownLatch latch = new CountDownLatch(1);
        holds.add(latch);
        return latch;
    }

    /** 이 테스트의 사용자(submitter)로 제출하고 id를 돌려준다. */
    private long submitAndGetId(String problemSlug, String code) throws Exception {
        long id = idOf(read(submit(token, problemSlug, code).andExpect(status().isAccepted()).andReturn()));
        submittedIds.add(id);
        return id;
    }

    private ResultActions submit(String token, String problemSlug, String code) throws Exception {
        return postJson(token, jsonMapper.writeValueAsString(Map.of("problemSlug", problemSlug, "code", code)));
    }

    private ResultActions postJson(String token, String body) throws Exception {
        return mockMvc.perform(post("/api/submissions")
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private Map<String, Object> getSubmission(String token, long id) throws Exception {
        return read(mockMvc.perform(get("/api/submissions/{id}", id).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andReturn());
    }

    private List<Map<String, Object>> list(String token, String problemSlug) throws Exception {
        return read(mockMvc.perform(get("/api/submissions")
                        .param("problemSlug", problemSlug)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andReturn());
    }

    private Map<String, Object> awaitStatus(long id, String expectedStatus) {
        return await().atMost(TIMEOUT)
                .until(() -> getSubmission(token, id), body -> expectedStatus.equals(body.get("status")));
    }

    /** 제출마다 따로 기다리지 않고 한 번에 기다린다. await()는 처음 확인하기 전에 0.1초를 쉬므로 제출이 많으면 그만큼 느려진다. */
    private void awaitAllDone(List<Long> ids) {
        await().atMost(TIMEOUT).until(() -> ids.stream().allMatch(id -> statusInDatabase(id) == SubmissionStatus.DONE));
    }

    private long insert(User user, Problem problem, Instant submittedAt) {
        return submissionRepository.save(new Submission(user, problem, "public class Main { }", submittedAt)).getId();
    }

    private SubmissionStatus statusInDatabase(long id) {
        return submissionRepository.findById(id).orElseThrow().getStatus();
    }

    private String tokenOf(String nickname) {
        return jwtTokenService.issue(userService.findOrCreate(nickname)).getTokenValue();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static void expectBadRequest(ResultActions result, String detail) throws Exception {
        result.andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.detail").value(detail))
                .andExpect(jsonPath("$.instance").value("/api/submissions"));
    }

    private static void expectProblemNotFound(ResultActions result) throws Exception {
        result.andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("PROBLEM_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("문제를 찾을 수 없어요."));
    }

    private static void expectUnauthorized(ResultActions result) throws Exception {
        result.andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.detail").value("로그인이 필요해요."));
    }

    private static <T> T read(MvcResult result) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$");
    }

    private static long idOf(Map<String, Object> body) {
        return ((Number) body.get("id")).longValue();
    }
}
