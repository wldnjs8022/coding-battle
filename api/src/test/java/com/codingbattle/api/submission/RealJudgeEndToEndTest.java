package com.codingbattle.api.submission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.codingbattle.api.TestcontainersConfiguration;
import com.codingbattle.judge.DockerJudge;
import com.codingbattle.judge.Judge;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import tools.jackson.databind.json.JsonMapper;

/**
 * 가짜 없이 처음부터 끝까지 확인한다. 웹 화면처럼 실제 HTTP로 로그인하고 제출한 뒤, 진짜 채점기(DockerJudge)가 Docker
 * 컨테이너에서 채점을 마칠 때까지 결과를 물어본다. 문제는 진짜 problems/ 폴더에서 읽는다.
 *
 * <p>다른 통합 테스트(@IntegrationTest)는 가짜 채점기와 테스트용 문제 폴더를 쓴다. 이 테스트는 설정이 달라서 Spring
 * 컨텍스트와 MySQL 컨테이너를 따로 띄운다. 채점 이미지는 Gradle이 테스트 전에 만든다(api/build.gradle).
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = "app.problems.dir=" + RealJudgeEndToEndTest.PROBLEMS_DIR)
@Import(TestcontainersConfiguration.class)
class RealJudgeEndToEndTest {

    /** 진짜 문제 폴더. Gradle은 테스트를 api/ 폴더에서 실행하므로 그 기준 경로다. */
    static final String PROBLEMS_DIR = "../problems";

    /** 채점은 보통 몇 초면 끝난다. 다른 빌드가 Docker를 함께 써서 느려질 때를 생각해 넉넉히 기다린다. */
    private static final Duration JUDGE_TIMEOUT = Duration.ofMinutes(2);

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    @LocalServerPort
    int port;

    @Autowired
    Judge judge;

    @Autowired
    JsonMapper jsonMapper;

    @Test
    void referenceSolutionIsAcceptedAndCodeThatDoesNotCompileIsACompileError() throws Exception {
        // 가짜 채점기가 끼어들지 않았는지 먼저 본다.
        assertThat(judge).isInstanceOf(DockerJudge.class);
        String token = logIn("e2e_judge");
        String referenceSolution = Files.readString(Path.of(PROBLEMS_DIR, "pair-sum", "solution", "Main.java"));

        long accepted = submit(token, "pair-sum", referenceSolution);
        long compileError = submit(token, "pair-sum", """
                public class Main {
                    public static void main(String[] args) {
                        System.out.println("세미콜론이 없다")
                    }
                }
                """);

        Map<String, Object> ac = awaitDone(token, accepted);
        assertThat(ac)
                .containsEntry("verdict", "AC")
                .containsEntry("failedCase", null)
                .containsEntry("message", null)
                .containsEntry("code", referenceSolution);
        assertThat((Integer) ac.get("timeMs")).isPositive();
        assertThat(ac.get("judgedAt")).isNotNull();

        Map<String, Object> ce = awaitDone(token, compileError);
        assertThat(ce)
                .containsEntry("verdict", "CE")
                .containsEntry("failedCase", null)
                .containsEntry("timeMs", null);
        // 컴파일러가 알려 준 줄 번호와 이유를 그대로 보여 준다.
        assertThat((String) ce.get("message")).contains("Main.java:3", "';' expected");

        // 내 제출 목록에는 방금 낸 둘이 최근 것부터 있다.
        List<Map<String, Object>> mine = read(get(token, "/api/submissions?problemSlug=pair-sum"));
        assertThat(mine).extracting(item -> ((Number) item.get("id")).longValue())
                .containsExactly(compileError, accepted);
    }

    private String logIn(String nickname) throws IOException, InterruptedException {
        HttpResponse<String> response = post(null, "/api/auth/login", Map.of("nickname", nickname));
        assertThat(response.statusCode()).isEqualTo(200);
        return JsonPath.read(response.body(), "$.token");
    }

    /** 제출하고 id를 돌려준다. 채점은 따로 돌므로 응답은 202와 결과를 볼 주소(Location)다. */
    private long submit(String token, String problemSlug, String code) throws IOException, InterruptedException {
        HttpResponse<String> response = post(
                token, "/api/submissions", Map.of("problemSlug", problemSlug, "code", code));
        assertThat(response.statusCode()).isEqualTo(202);
        long id = ((Number) JsonPath.read(response.body(), "$.id")).longValue();
        assertThat(response.headers().firstValue(HttpHeaders.LOCATION)).hasValue("/api/submissions/" + id);
        return id;
    }

    /** 웹 화면처럼 채점이 끝날(DONE) 때까지 결과를 물어본다. */
    private Map<String, Object> awaitDone(String token, long id) {
        return await().atMost(JUDGE_TIMEOUT)
                .pollInterval(Duration.ofMillis(500))
                .until(() -> read(get(token, "/api/submissions/" + id)), body -> "DONE".equals(body.get("status")));
    }

    private HttpResponse<String> get(String token, String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri(path))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return response;
    }

    private HttpResponse<String> post(String token, String path, Object body) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(body)));
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private static <T> T read(HttpResponse<String> response) {
        return JsonPath.read(response.body(), "$");
    }
}
