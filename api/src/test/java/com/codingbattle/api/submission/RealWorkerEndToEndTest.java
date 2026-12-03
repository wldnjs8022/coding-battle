package com.codingbattle.api.submission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.codingbattle.api.SubmissionJudgedEvents;
import com.codingbattle.api.TestcontainersConfiguration;
import com.codingbattle.api.problem.Problem;
import com.codingbattle.api.problem.ProblemRepository;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserRepository;
import com.codingbattle.common.judge.JudgeQueues;
import com.codingbattle.common.judge.Verdict;
import com.jayway.jsonpath.JsonPath;
import com.rabbitmq.client.AMQP;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * 2단계의 완성 조건을 가짜 없이 확인한다. "채점 중에 워커를 kill -9 해도, 같은 결과를 두 번 보내도 결과는 한 번만 반영된다."
 *
 * <p>진짜 채점 워커(judge-worker의 bootJar)를 자식 JVM으로 띄워 진짜 Docker로 채점하게 한다. api, MySQL, RabbitMQ, 아웃박스
 * 릴레이도 모두 진짜다. 다른 통합 테스트(@IntegrationTest)는 judge.request를 FakeWorker가 받는다. 이 테스트는 설정이 달라서
 * Spring 컨텍스트와 MySQL, RabbitMQ 컨테이너를 따로 띄우므로, FakeWorker가 붙은 RabbitMQ와 섞이지 않고 요청은 진짜 워커만 받는다.
 *
 * <p>워커 jar와 채점 이미지는 Gradle이 테스트 전에 만든다(api/build.gradle). 워커의 로그는 api/build/judge-worker-logs/에
 * 남는다. 테스트가 끝난 뒤 worker-1.log와 worker-2.log를 열어 보면 같은 요청이 두 워커에게 한 번씩 배달된 것이 보인다.
 *
 * <p>이 테스트만 다시 돌려 보려면 {@code ./gradlew :api:test --tests '*RealWorkerEndToEndTest' --rerun}처럼 --rerun을
 * 붙인다. 붙이지 않으면 Gradle은 입력(코드, 워커 jar, 문제 파일, 테스트 필터 등)이 지난번과 같을 때 테스트를 돌리지 않고
 * 지난 결과를 다시 쓴다. 그대로 두었으면 UP-TO-DATE, 빌드 폴더를 지웠으면 빌드 캐시에서 꺼내 쓰는 FROM-CACHE다
 * (gradle.properties의 org.gradle.caching=true). 어느 쪽이든 워커를 띄우지도 죽이지도 않고 BUILD SUCCESSFUL이 나온다.
 * FROM-CACHE일 때 보이는 워커 로그는 캐시에 넣어 둔 지난 실행의 것이다.
 */
// AI 힌트는 쓰지 않는다. 환경 변수로 켜 두었어도 진짜 Claude 클라이언트를 만들지 않게 끈다(IntegrationTest와 같다).
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {"app.problems.dir=" + RealWorkerEndToEndTest.PROBLEMS_DIR, "app.ai-hint.enabled=false"})
@Import({TestcontainersConfiguration.class, RealWorkerEndToEndTest.CountJudgedEvents.class})
class RealWorkerEndToEndTest {

    /** 진짜 문제 폴더. 워커도 같은 폴더를 읽어야 테스트셋 해시가 맞는다. Gradle은 테스트를 api/ 폴더에서 실행하므로 그 기준 경로다. */
    static final String PROBLEMS_DIR = "../problems";

    private static final String SLUG = "pair-sum";
    private static final Path WORKER_LOG_DIR = Path.of("build", "judge-worker-logs");

    /**
     * 느린 풀이가 테스트마다 쉬는 시간. pair-sum의 테스트 18개를 모두 돌리면 채점이 16초쯤 걸려서, 채점하는 도중에 워커를
     * 죽일 틈이 넉넉하다. 테스트 하나는 JVM을 띄우는 시간을 합쳐도 1초 안쪽이라 시간 제한(2초)에는 걸리지 않는다.
     */
    private static final int SLEEP_PER_TEST_MS = 800;

    /** 워커가 뜨고 요청을 받아 채점 컨테이너를 띄우기까지. 보통 5초 안쪽이다. */
    private static final Duration START_TIMEOUT = Duration.ofMinutes(1);
    /** 채점 컨테이너가 뜬 뒤 워커를 죽이기 전에 기다리는 시간. 그동안 컴파일을 마치고 테스트를 몇 개 돌린다. */
    private static final Duration MID_JUDGING_PAUSE = Duration.ofSeconds(3);
    /** 다시 뜬 워커가 처음부터 다시 채점을 마치기까지. 보통 20초 안쪽이다. 다른 빌드가 Docker를 함께 쓰면 느려지므로 넉넉히 둔다. */
    private static final Duration JUDGE_TIMEOUT = Duration.ofMinutes(3);
    /** api의 결과 리스너가 judge.result에 넣은 메시지를 처리하기까지. */
    private static final Duration RESULT_TIMEOUT = Duration.ofSeconds(10);
    /** 죽은 워커가 남긴 채점 컨테이너가 혼자 채점을 마치고 지워지기까지. */
    private static final Duration ORPHAN_TIMEOUT = Duration.ofMinutes(2);

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    RabbitMQContainer rabbit;

    @Autowired
    RabbitTemplate rabbitTemplate;

    @Autowired
    SubmissionJudgedEvents judgedEvents;

    @Autowired
    SubmissionRepository submissionRepository;

    @Autowired
    UserRepository userRepository;

    @Autowired
    ProblemRepository problemRepository;

    /** 이 테스트가 띄운 워커. 테스트가 중간에 실패해도 @AfterEach가 모두 끈다. */
    private final List<JudgeWorkerProcess> workers = new ArrayList<>();

    /** 이 테스트의 워커가 띄웠다가, 워커가 죽거나 꺼지는 바람에 혼자 남았을 수 있는 채점 컨테이너. */
    private final Set<String> leftContainers = new HashSet<>();

    /** SubmissionJudgedEvent를 제출마다 센다. FakeWorker가 든 MessagingTestConfiguration 대신 이것만 가져온다. */
    @TestConfiguration(proxyBeanMethods = false)
    static class CountJudgedEvents {

        @Bean
        SubmissionJudgedEvents submissionJudgedEvents() {
            return new SubmissionJudgedEvents();
        }
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.MINUTES)
    void resultIsAppliedOnceEvenIfTheWorkerIsKilledMidJudgingAndTheResultIsSentTwice() throws Exception {
        String nickname = "e2e_kill_worker";
        String token = logIn(nickname);
        long id = submit(token, slowReferenceSolution());

        // 1. 워커 1이 요청을 받아 채점을 시작한다. JUDGING을 보내고 채점 컨테이너를 띄운다. 컨테이너가 컴파일을 마치고
        //    테스트를 몇 개 돌릴 때까지 조금 더 둔다. 이제 정말 "채점하는 도중"이다.
        JudgeWorkerProcess worker1 = startWorker("worker-1");
        awaitStatus(token, id, "JUDGING", START_TIMEOUT, worker1);
        await("judge container started by " + worker1)
                .atMost(START_TIMEOUT)
                .failFast("worker 1 exited: " + worker1, () -> !worker1.isAlive())
                .until(() -> !worker1.judgeContainers().isEmpty());
        Thread.sleep(MID_JUDGING_PAUSE.toMillis());

        // 2. 채점하는 도중에 워커 1을 kill -9 한다. 워커는 결과(DONE)를 보내지도, 요청을 ack하지도 못하고 죽는다.
        //    RabbitMQ는 워커의 연결이 끊긴 것을 보고 ack받지 못한 요청을 큐로 되돌린다. 제출은 JUDGING에 머문다.
        //    워커가 띄운 채점 컨테이너는 워커가 죽어도 혼자 남아 채점을 마저 하고, 끝나면 Docker가 지운다(--rm).
        Set<String> orphaned = worker1.kill();
        leftContainers.addAll(orphaned);
        assertThat(orphaned).as("judge containers worker 1 was running when it was killed").hasSize(1);
        assertThat(getSubmission(token, id)).containsEntry("status", "JUDGING");

        // 3. 워커 2를 띄운다. 큐로 되돌아온 같은 요청을 받아 처음부터 다시 채점하고, DONE이 RabbitMQ에 들어간 것을 확인한
        //    뒤에야 요청을 ack한다.
        JudgeWorkerProcess worker2 = startWorker("worker-2");
        Map<String, Object> done = awaitStatus(token, id, "DONE", JUDGE_TIMEOUT, worker2);
        assertThat(done)
                .containsEntry("verdict", "AC")
                .containsEntry("failedCase", null)
                .containsEntry("message", null);
        assertThat((Integer) done.get("timeMs")).isPositive();

        // 요청은 정말로 두 번 배달됐다. 워커 1은 처음 배달된 요청을 받았고(redelivered=false) ack하지 못했다. 워커 2는 같은
        // 요청을 다시 받았다(redelivered=true). x-delivery-count는 그 요청이 ack 없이 큐로 돌아온 횟수를 RabbitMQ가 센 값이다.
        String tookFirst = "Submission " + id + ": took a judge request for '" + SLUG + "' (redelivered=false";
        String tookAgain = "Submission " + id + ": took a judge request for '" + SLUG
                + "' \\(redelivered=true, x-delivery-count=[1-9]";
        String acked = "Submission " + id + ": acked the request";
        assertThat(worker1.log()).as("log of %s", worker1).contains(tookFirst).doesNotContain(acked);
        assertThat(worker2.log()).as("log of %s", worker2).containsPattern(tookAgain).contains(acked);

        // 결과는 한 번만 반영됐다. 3단계에서 대결 점수를 매길 이벤트(SubmissionJudgedEvent)도 한 번만 났다.
        // 커밋 뒤에 받는 쪽은 결과가 화면에 보인 직후에 불릴 수 있어서 잠깐 기다린다.
        await().atMost(RESULT_TIMEOUT)
                .untilAsserted(() -> assertThat(judgedEvents.of(id)).containsExactly(Verdict.AC));
        assertThat(judgedEvents.publishedCount(id)).isOne();

        // 4. 같은 제출에 대한 다른 결과(WA)를 손으로 한 번 더 judge.result에 넣는다. 관리 화면의 Publish message처럼
        //    content_type 하나만 붙인다. 워커가 결과를 보낸 뒤 ack하기 전에 죽었다면 이렇게 결과가 두 번 온다.
        publishByHand(JudgeQueues.RESULT, """
                {"submissionId": %d, "status": "DONE", "verdict": "WA", "failedCase": "03", "timeMs": 5,
                 "message": "손으로 보낸 두 번째 결과"}""".formatted(id));
        awaitEarlierResultsHandled(nickname);

        // 이미 DONE인 제출이라 조건부 UPDATE(WHERE status <> 'DONE')가 0행을 바꿨고, api는 그 결과를 버렸다. 처음 반영한
        // 결과(판정, 채점 시각까지)가 그대로이고 이벤트도 더 나지 않았다.
        assertThat(getSubmission(token, id)).isEqualTo(done);
        assertThat(judgedEvents.publishedCount(id)).isOne();
        assertThat(judgedEvents.of(id)).containsExactly(Verdict.AC);
    }

    /**
     * 워커를 모두 끄고, 이 테스트의 워커가 남긴 채점 컨테이너가 혼자 끝나기를 기다린다. 테스트가 중간에 실패해도 돈다.
     *
     * <p>컨테이너를 지우지 않고 기다리기만 한다. --rm으로 만든 컨테이너라 채점을 마치면 Docker가 지운다. 기다리는 것도 이
     * 테스트의 워커가 띄운 컨테이너뿐이다. 다른 judge- 컨테이너는 같은 때 도는 judge-core 테스트의 것일 수 있어서 건드리지 않는다.
     */
    @AfterEach
    void stopWorkersAndWaitForTheirContainers() throws InterruptedException {
        for (JudgeWorkerProcess worker : workers) {
            leftContainers.addAll(worker.stop());
        }
        await("judge containers " + leftContainers + " to finish by themselves")
                .atMost(ORPHAN_TIMEOUT)
                .pollInterval(Duration.ofSeconds(1))
                .until(() -> Collections.disjoint(JudgeWorkerProcess.allJudgeContainers(), leftContainers));
    }

    /** 이 테스트의 RabbitMQ와 진짜 problems/ 폴더를 쓰는 워커를 띄운다. 동시에 채점하는 수 같은 나머지 설정은 워커의 기본값이다. */
    private JudgeWorkerProcess startWorker(String name) throws IOException {
        JudgeWorkerProcess worker = JudgeWorkerProcess.start(WORKER_LOG_DIR.resolve(name + ".log"), List.of(
                "--spring.rabbitmq.host=" + rabbit.getHost(),
                "--spring.rabbitmq.port=" + rabbit.getAmqpPort(),
                "--spring.rabbitmq.username=" + rabbit.getAdminUsername(),
                "--spring.rabbitmq.password=" + rabbit.getAdminPassword(),
                "--app.problems.dir=" + Path.of(PROBLEMS_DIR).toAbsolutePath().normalize()));
        workers.add(worker);
        return worker;
    }

    /**
     * pair-sum의 정답 풀이(problems/pair-sum/solution/Main.java)에서 main이 시작하자마자 잠깐 쉬게 바꾼 코드. 답은 맞지만
     * 테스트마다 {@value #SLEEP_PER_TEST_MS}ms씩 늦어서, 채점하는 도중에 워커를 죽일 수 있다.
     */
    private static String slowReferenceSolution() throws IOException {
        String solution = Files.readString(Path.of(PROBLEMS_DIR, SLUG, "solution", "Main.java"));
        String slow = solution.replace("throws IOException {",
                "throws IOException, InterruptedException {\n        Thread.sleep(" + SLEEP_PER_TEST_MS + ");");
        assertThat(slow).as("Thread.sleep added to main()").isNotEqualTo(solution);
        return slow;
    }

    /** content_type 하나만 붙인 메시지를 넣는다. Spring의 변환기를 거치지 않으므로 __TypeId__ 같은 다른 헤더는 없다. */
    private void publishByHand(String queue, String json) {
        AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder().contentType("application/json").build();
        rabbitTemplate.execute(channel -> {
            channel.basicPublish("", queue, properties, json.getBytes(StandardCharsets.UTF_8));
            return null;
        });
    }

    /**
     * 앞서 judge.result에 넣은 메시지가 모두 처리될 때까지 기다린다. api의 결과 리스너는 consumer 하나가 받은 순서대로
     * 처리하므로, 뒤에 넣은 표시용 JUDGING이 반영됐다면 그 앞의 메시지는 처리가 끝났다. 표시용 제출은 아웃박스를 거치지 않고
     * DB에 바로 넣어서 워커에게 가지 않는다.
     */
    private void awaitEarlierResultsHandled(String nickname) {
        User user = userRepository.findByNickname(nickname).orElseThrow();
        Problem problem = problemRepository.findBySlug(SLUG).orElseThrow();
        long marker = submissionRepository.save(new Submission(user, problem, "// marker", Instant.now())).getId();
        publishByHand(JudgeQueues.RESULT, "{\"submissionId\": %d, \"status\": \"JUDGING\"}".formatted(marker));
        await().atMost(RESULT_TIMEOUT).until(
                () -> submissionRepository.findById(marker).orElseThrow().getStatus() == SubmissionStatus.JUDGING);
    }

    private String logIn(String nickname) throws IOException, InterruptedException {
        HttpResponse<String> response = post(null, "/api/auth/login", Map.of("nickname", nickname));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JsonPath.read(response.body(), "$.token");
    }

    /** 제출하고 id를 돌려준다. api는 저장만 하고 바로 202로 답한다. 채점 요청은 아웃박스 릴레이가 따로 보낸다. */
    private long submit(String token, String code) throws IOException, InterruptedException {
        HttpResponse<String> response = post(token, "/api/submissions", Map.of("problemSlug", SLUG, "code", code));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(202);
        return ((Number) JsonPath.read(response.body(), "$.id")).longValue();
    }

    /** 웹 화면처럼 제출이 status가 될 때까지 결과를 물어본다. 그 전에 워커가 꺼지면 바로 실패한다. */
    private Map<String, Object> awaitStatus(
            String token, long id, String status, Duration timeout, JudgeWorkerProcess worker) {
        return await("submission " + id + " to be " + status + " (" + worker + ")")
                .atMost(timeout)
                .pollInterval(Duration.ofMillis(200))
                .failFast("the worker exited: " + worker, () -> !worker.isAlive())
                .until(() -> getSubmission(token, id), body -> status.equals(body.get("status")));
    }

    private Map<String, Object> getSubmission(String token, long id) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri("/api/submissions/" + id))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JsonPath.read(response.body(), "$");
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
}
