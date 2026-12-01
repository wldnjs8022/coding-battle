package com.codingbattle.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codingbattle.api.IntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class AuthApiTest {

    private static final String NICKNAME_RULE = "닉네임은 2~20자의 한글, 영문, 숫자, _만 쓸 수 있어요.";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    JwtDecoder jwtDecoder;

    @Test
    void loginCreatesUserAndReturnsTokenThatWorksOnMe() throws Exception {
        MvcResult result = mockMvc.perform(login("jiwon_1"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.token").isString())
                .andExpect(jsonPath("$.user.id").isNumber())
                .andExpect(jsonPath("$.user.nickname").value("jiwon_1"))
                .andReturn();
        Map<String, Object> body = read(result, "$");
        assertThat(body).containsOnlyKeys("token", "expiresAt", "user");
        String token = read(result, "$.token");
        long userId = userIdOf(result);

        // 토큰 안의 내용도 계약대로인지 본다: HS256 서명, 발급자, subject는 사용자 id, nickname 클레임.
        Jwt jwt = jwtDecoder.decode(token);
        assertThat(jwt.getHeaders()).containsEntry("alg", "HS256");
        // getIssuer()는 iss를 URL로 바꾸려다 실패하므로 문자열로 읽는다.
        assertThat(jwt.getClaimAsString(JwtClaimNames.ISS)).isEqualTo("coding-battle");
        assertThat(jwt.getSubject()).isEqualTo(String.valueOf(userId));
        assertThat(jwt.getClaimAsString("nickname")).isEqualTo("jiwon_1");

        mockMvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"id": %d, "nickname": "jiwon_1"}
                        """.formatted(userId), JsonCompareMode.STRICT));
    }

    @Test
    void expiresAtIsAnIsoInstantAboutTwelveHoursAhead() throws Exception {
        Instant before = Instant.now();
        MvcResult result = mockMvc.perform(login("expiry_check"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expiresAt").isString())
                .andReturn();
        Instant after = Instant.now();

        // Instant.parse는 "+09:00" 같은 오프셋도 받아 주므로, UTC(Z)이고 초 단위까지인지는 문자열로 따로 확인한다.
        String rawExpiresAt = read(result, "$.expiresAt");
        assertThat(rawExpiresAt).matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z");
        Instant expiresAt = Instant.parse(rawExpiresAt);

        assertThat(expiresAt).isBetween(
                before.plus(Duration.ofHours(12)).minusSeconds(60),
                after.plus(Duration.ofHours(12)).plusSeconds(60));
        // 응답의 expiresAt은 토큰 안의 exp와 같은 시각이다.
        assertThat(jwtDecoder.decode(read(result, "$.token")).getExpiresAt()).isEqualTo(expiresAt);
    }

    @Test
    void sameNicknameTwiceLogsIntoTheSameUser() throws Exception {
        long first = userIdOf(mockMvc.perform(login("twice_user")).andExpect(status().isOk()).andReturn());
        long second = userIdOf(mockMvc.perform(login("twice_user")).andExpect(status().isOk()).andReturn());

        assertThat(second).isEqualTo(first);
    }

    @Test
    void nicknamesIgnoreCaseAndKeepTheFirstSpelling() throws Exception {
        MvcResult first = mockMvc.perform(login("CaseNick")).andExpect(status().isOk()).andReturn();
        MvcResult second = mockMvc.perform(login("casenick")).andExpect(status().isOk()).andReturn();

        assertThat(userIdOf(second)).isEqualTo(userIdOf(first));
        assertThat((String) read(second, "$.user.nickname")).isEqualTo("CaseNick");
    }

    @Test
    void nicknameIsTrimmedBeforeValidation() throws Exception {
        mockMvc.perform(login("  abc  "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.nickname").value("abc"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"지원", "ab", "abcdefghij0123456789", "Ji_won_99", "코테_대결"})
    void acceptsValidNicknames(String nickname) throws Exception {
        mockMvc.perform(login(nickname))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.nickname").value(nickname));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "a",                      // 1자
            "abcdefghij0123456789x",  // 21자
            "jiwon!",                 // 특수 문자
            "ji won",                 // 가운데 공백
            "ji-won",                 // 하이픈
            "ㄱㄴㄷ",                  // 완성되지 않은 한글(자모)
            "",
            "   "})
    void rejectsInvalidNicknames(String nickname) throws Exception {
        mockMvc.perform(login(nickname))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value("Bad Request"))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.detail").value(NICKNAME_RULE))
                .andExpect(jsonPath("$.instance").value("/api/auth/login"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"nickname\": null}"})
    void rejectsMissingNickname(String body) throws Exception {
        mockMvc.perform(loginWithBody(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.detail").value(NICKNAME_RULE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"nickname\":", "not json", ""})
    void rejectsMalformedJson(String body) throws Exception {
        mockMvc.perform(loginWithBody(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.detail").value("요청 형식이 올바르지 않아요."));
    }

    @Test
    void loginIgnoresAStaleAuthorizationHeader() throws Exception {
        // 만료되거나 망가진 토큰을 들고 있는 브라우저도 다시 로그인할 수 있어야 한다.
        mockMvc.perform(login("stale_header").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-valid-token"))
                .andExpect(status().isOk());
    }

    private MockHttpServletRequestBuilder login(String nickname) {
        return loginWithBody(jsonMapper.writeValueAsString(Map.of("nickname", nickname)));
    }

    private static MockHttpServletRequestBuilder loginWithBody(String body) {
        return post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private static <T> T read(MvcResult result, String jsonPath) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), jsonPath);
    }

    private static long userIdOf(MvcResult result) throws Exception {
        Number id = read(result, "$.user.id");
        return id.longValue();
    }
}
