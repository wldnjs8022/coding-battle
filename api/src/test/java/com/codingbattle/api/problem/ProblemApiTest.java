package com.codingbattle.api.problem;

import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.user.UserService;
import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.ProblemLoader;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class ProblemApiTest {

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

    private String bearerToken;

    @BeforeEach
    void logIn() {
        bearerToken = "Bearer " + jwtTokenService.issue(userService.findOrCreate("problem_reader")).getTokenValue();
    }

    @Test
    void listRequiresToken() throws Exception {
        mockMvc.perform(get("/api/problems"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.detail").value("로그인이 필요해요."))
                .andExpect(jsonPath("$.instance").value("/api/problems"));
    }

    @Test
    void listsProblemsSortedBySlug() throws Exception {
        // 테스트용 문제는 폴더 이름(slug) 순서대로 들어가서 id 순서와 slug 순서가 같다. 그러면 정렬을 빼먹어
        // id 순서로 나와도 테스트가 통과한다. id는 가장 크지만 slug는 가장 앞인 문제를 더 넣어서 정렬을 정말 검사한다.
        Problem sortCheck = problemRepository.save(new Problem(
                new ProblemDefinition("aaa-sort-check", "정렬 확인용", "본문", 500, 64, List.of(), List.of(), "0".repeat(64)),
                Instant.now()));
        try {
            // 목록의 줄에는 힌트 수(hintCount)도 없다. 상세에만 있다. STRICT라서 필드가 늘면 실패한다.
            mockMvc.perform(get("/api/problems").header(HttpHeaders.AUTHORIZATION, bearerToken))
                    .andExpect(status().isOk())
                    .andExpect(content().json("""
                            [
                              {"slug": "aaa-sort-check", "title": "정렬 확인용", "timeLimitMs": 500, "memoryMb": 64},
                              {"slug": "max-number", "title": "가장 큰 수", "timeLimitMs": 2000, "memoryMb": 256},
                              {"slug": "sum-two", "title": "두 정수의 합", "timeLimitMs": 1000, "memoryMb": 128}
                            ]
                            """, JsonCompareMode.STRICT));
        } finally {
            problemRepository.delete(sortCheck);
        }
    }

    @Test
    void returnsProblemDetailWithoutHints() throws Exception {
        String statementMd = new ProblemLoader()
                .load(Path.of(IntegrationTest.PROBLEMS_FIXTURE_DIR, "sum-two"))
                .statementMd();
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("slug", "sum-two");
        expected.put("title", "두 정수의 합");
        expected.put("statementMd", statementMd);
        expected.put("timeLimitMs", 1000);
        expected.put("memoryMb", 128);
        expected.put("hintCount", 2);

        mockMvc.perform(get("/api/problems/sum-two").header(HttpHeaders.AUTHORIZATION, bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.statementMd", startsWith("## 문제")))
                // 힌트는 개수(hintCount)만 있다. STRICT라서 위에 없는 필드(예: hints)가 응답에 있으면 실패한다.
                .andExpect(content().json(jsonMapper.writeValueAsString(expected), JsonCompareMode.STRICT));
    }

    /**
     * hintCount는 문제에 저장된 글 힌트 수(대결과 같은 수)다. 본문은 여기서 주지 않는다. 연습 화면은
     * GET /api/problems/{slug}/hints/{level}로 한 단계씩 받는다(practice.PracticeHintApiTest).
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void hintCountIsTheNumberOfStoredHints(int count) throws Exception {
        List<String> hints = List.of("힌트 수 확인용 1단계", "힌트 수 확인용 2단계").subList(0, count);
        Problem problem = problemRepository.save(new Problem(
                new ProblemDefinition("hint-count-check", "힌트 수 확인용", "본문", 500, 64, hints, List.of(), "0".repeat(64)),
                Instant.now()));
        try {
            Map<String, Object> expected = new LinkedHashMap<>();
            expected.put("slug", "hint-count-check");
            expected.put("title", "힌트 수 확인용");
            expected.put("statementMd", "본문");
            expected.put("timeLimitMs", 500);
            expected.put("memoryMb", 64);
            expected.put("hintCount", count);

            // STRICT라서 힌트 본문이 어느 필드로든 실려 오면 실패한다.
            mockMvc.perform(get("/api/problems/hint-count-check").header(HttpHeaders.AUTHORIZATION, bearerToken))
                    .andExpect(status().isOk())
                    .andExpect(content().json(jsonMapper.writeValueAsString(expected), JsonCompareMode.STRICT));
        } finally {
            problemRepository.delete(problem);
        }
    }

    @Test
    void unknownSlugIsNotFound() throws Exception {
        mockMvc.perform(get("/api/problems/no-such-problem").header(HttpHeaders.AUTHORIZATION, bearerToken))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value("Not Found"))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.code").value("PROBLEM_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("문제를 찾을 수 없어요."))
                .andExpect(jsonPath("$.instance").value("/api/problems/no-such-problem"));
    }

    /** slug는 글자 그대로 비교한다. 한 문제가 여러 주소로 열리지 않는다(V2 마이그레이션). */
    @ParameterizedTest
    @ValueSource(strings = {"SUM-TWO", "sùm-two", "sum-two "})
    void slugMustMatchExactly(String slug) throws Exception {
        mockMvc.perform(get("/api/problems/{slug}", slug).header(HttpHeaders.AUTHORIZATION, bearerToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROBLEM_NOT_FOUND"));
    }
}
