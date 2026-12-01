package com.codingbattle.api.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.user.UserService;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;

/**
 * 컨트롤러에 닿기 전에 거절된 요청의 응답을 확인한다. 이런 요청은 서블릿 컨테이너가 /error로 다시 보내는데,
 * MockMvc는 이 과정을 흉내 내지 않으므로 실제 서버에 HTTP로 보낸다.
 */
@IntegrationTest
class ApiErrorControllerTest {

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    @LocalServerPort
    int port;

    @Autowired
    UserService userService;

    @Autowired
    JwtTokenService jwtTokenService;

    private String bearerToken;

    @BeforeEach
    void logIn() {
        bearerToken = "Bearer " + jwtTokenService.issue(userService.findOrCreate("firewall_tester")).getTokenValue();
    }

    /**
     * Spring Security 방화벽은 %25(인코딩된 %), %3B(인코딩된 ;), //가 든 주소를 400으로 막는다. 이때 토큰이 맞는데도
     * 401이 나가면 웹 화면은 로그인이 풀린 줄 알고 로그아웃한다.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/api/problems/100%25", "/api/problems/a%3Bb", "//api/problems"})
    void requestRejectedByTheFirewallIsBadRequestEvenWithAValidToken(String path) throws Exception {
        HttpResponse<String> response = send(path);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE)).hasValue("application/problem+json");
        assertThat(read(response, "$.status", Integer.class)).isEqualTo(400);
        assertThat(read(response, "$.code", String.class)).isEqualTo("INVALID_REQUEST");
        assertThat(read(response, "$.detail", String.class)).isEqualTo("요청 형식이 올바르지 않아요.");
        // instance는 /error가 아니라 사용자가 보낸 원래 경로다.
        assertThat(read(response, "$.instance", String.class)).isEqualTo(path);
    }

    @Test
    void errorPathOpenedDirectlyIsNotFound() throws Exception {
        HttpResponse<String> response = send("/error");

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(read(response, "$.code", String.class)).isEqualTo("NOT_FOUND");
    }

    private HttpResponse<String> send(String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header(HttpHeaders.AUTHORIZATION, bearerToken)
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static <T> T read(HttpResponse<String> response, String jsonPath, Class<T> type) {
        return JsonPath.parse(response.body()).read(jsonPath, type);
    }
}
