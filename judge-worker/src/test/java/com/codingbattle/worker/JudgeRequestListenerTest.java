package com.codingbattle.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.codingbattle.common.judge.JudgeQueues;
import com.codingbattle.common.judge.JudgeRequestMessage;
import com.codingbattle.common.judge.JudgeResultMessage;
import com.codingbattle.common.judge.JudgeResultMessage.Status;
import com.codingbattle.common.judge.Verdict;
import com.codingbattle.common.problem.ProblemLoader;
import com.codingbattle.judge.JudgeRequest;
import com.codingbattle.judge.JudgeResult;
import com.codingbattle.worker.TestQueues.Counts;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageListenerContainer;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/**
 * 워커가 요청을 받아 결과를 보내고 ack하는 흐름을 진짜 RabbitMQ로 확인한다. 채점은 {@link FakeJudge}가 한다.
 */
@WorkerIntegrationTest
class JudgeRequestListenerTest {

    private static final String SUM_TWO_HASH = new ProblemLoader()
            .load(Path.of(WorkerIntegrationTest.PROBLEMS_FIXTURE_DIR, "sum-two"))
            .testsetHash();
    /** 처음 배달까지 합쳐 RabbitMQ가 요청을 consumer에게 주는 최대 횟수. 실패가 x-delivery-limit을 넘으면 DLQ로 간다. */
    private static final int MAX_DELIVERIES = JudgeQueues.REQUEST_DELIVERY_LIMIT + 1;

    @Autowired
    FakeJudge fakeJudge;
    @Autowired
    RabbitTemplate rabbitTemplate;
    @Autowired
    RabbitAdmin rabbitAdmin;
    @Autowired
    RabbitListenerEndpointRegistry listenerRegistry;
    @Autowired
    RabbitMQContainer rabbit;

    private TestQueues queues;

    @BeforeEach
    void setUp() {
        queues = new TestQueues(rabbitTemplate, rabbit);
    }

    @Test
    void sendsJudgingThenDoneAndAcksTheRequestOnlyAfterDoneIsConfirmed() {
        long id = TestQueues.newSubmissionId();
        String code = FakeJudge.uniqueCode("wrong answer");
        CountDownLatch release = new CountDownLatch(1);
        fakeJudge.willWaitThenReturn(code, release, new JudgeResult(Verdict.WA, "02", 15, null));

        try {
            queues.sendRequest(new JudgeRequestMessage(id, "sum-two", SUM_TWO_HASH, code));

            // 채점을 시작하면 JUDGING부터 보낸다. 채점하는 동안 요청은 워커가 ack하지 않은 채 들고 있다(unacked 1).
            assertThat(queues.results(id, 1)).containsExactly(JudgeResultMessage.judging(id));
            await().atMost(TestQueues.TIMEOUT)
                    .untilAsserted(() -> assertThat(queues.counts(JudgeQueues.REQUEST)).isEqualTo(new Counts(0, 1)));
        } finally {
            release.countDown(); // 위에서 실패해도 consumer 스레드를 붙잡아 두지 않는다
        }

        assertThat(queues.results(id, 1)).containsExactly(JudgeResultMessage.done(id, Verdict.WA, "02", 15, null));
        // DONE이 확인된 뒤에 ack했으므로 요청은 큐에서 사라졌다.
        awaitRequestQueueEmpty();
        JudgeRequest judged = fakeJudge.requestFor(code);
        assertThat(judged.problem().slug()).isEqualTo("sum-two");
        assertThat(judged.problem().testCases()).hasSize(2);
        assertThat(fakeJudge.timesJudged(code)).isEqualTo(1);
    }

    @Test
    void publishedResultIsPersistentJsonThatPlainJacksonCanRead() {
        long id = TestQueues.newSubmissionId();
        String code = FakeJudge.uniqueCode("wire format");
        String compilerOutput = "Main.java:1: error: ';' expected";
        fakeJudge.willReturn(code, new JudgeResult(Verdict.CE, null, null, compilerOutput));

        queues.sendRequest(new JudgeRequestMessage(id, "sum-two", SUM_TWO_HASH, code));

        Message done = queues.receiveResults(id, 2).stream()
                .filter(message -> TestQueues.read(message).status() == Status.DONE)
                .findFirst()
                .orElseThrow();
        // api는 content_type을 보고 JSON으로 읽는다. persistent라서 RabbitMQ가 다시 켜져도 결과가 남는다.
        assertThat(done.getMessageProperties().getContentType()).isEqualTo("application/json");
        assertThat(done.getMessageProperties().getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(new String(done.getBody(), StandardCharsets.UTF_8))
                .contains("\"submissionId\":" + id, "\"status\":\"DONE\"", "\"verdict\":\"CE\"");
        assertThat(TestQueues.read(done))
                .isEqualTo(JudgeResultMessage.done(id, Verdict.CE, null, null, compilerOutput));
    }

    @Test
    void consumesARequestTypedByHandWithOnlyAContentType() {
        long id = TestQueues.newSubmissionId();
        String code = FakeJudge.uniqueCode("typed by hand");
        // 관리 화면의 Publish message에 적듯 필드 순서를 바꾸고 줄도 바꿨다. __TypeId__ 같은 헤더는 없다.
        queues.sendRawRequest("""
                {
                  "code": "%s",
                  "problemSlug": "sum-two",
                  "submissionId": %d,
                  "testsetHash": "%s"
                }
                """.formatted(code, id, SUM_TWO_HASH));

        assertThat(queues.results(id, 2)).containsExactlyInAnyOrder(
                JudgeResultMessage.judging(id), JudgeResultMessage.done(id, Verdict.AC, null, 1, null));
        assertThat(fakeJudge.timesJudged(code)).isEqualTo(1);
        awaitRequestQueueEmpty();
    }

    @Test
    void requestWithoutAContentTypeIsStillReadAsJson() {
        long id = TestQueues.newSubmissionId();
        String code = FakeJudge.uniqueCode("no content type");
        // 관리 화면에서 content_type을 빼고 보낸 요청. Spring AMQP는 content_type을 기본값 application/octet-stream으로 두고,
        // 변환기는 그 값을 JSON으로 여긴다(assumeSupportedContentType). 그래서 DLQ로 가지 않고 채점된다.
        queues.sendRawRequest(TestQueues.PLAIN_JSON.writeValueAsString(
                new JudgeRequestMessage(id, "sum-two", SUM_TWO_HASH, code)), null);

        assertThat(queues.results(id, 2)).containsExactlyInAnyOrder(
                JudgeResultMessage.judging(id), JudgeResultMessage.done(id, Verdict.AC, null, 1, null));
        assertThat(fakeJudge.timesJudged(code)).isEqualTo(1);
        awaitRequestQueueEmpty();
    }

    @Test
    void requestWhoseContentTypeIsNotJsonGoesStraightToTheDeadLetterQueue() {
        long id = TestQueues.newSubmissionId();
        String code = FakeJudge.uniqueCode("text content type");
        // 본문은 올바른 JSON이지만 content_type이 text/plain이라 변환기가 JSON으로 읽지 않는다. 다시 배달해도 마찬가지라서
        // Spring AMQP가 다시 넣지 않고 거절하고(requeue=false), 요청은 채점되지 않은 채 바로 DLQ로 간다.
        queues.sendRawRequest(TestQueues.PLAIN_JSON.writeValueAsString(
                new JudgeRequestMessage(id, "sum-two", SUM_TWO_HASH, code)), "text/plain");

        Message deadLetter = queues.receiveDeadLetter(body -> body.contains(code));
        assertThat(deadLetter.getMessageProperties().<String>getHeader("x-first-death-reason")).isEqualTo("rejected");
        assertThat(fakeJudge.timesJudged(code)).isZero();
        awaitRequestQueueEmpty();
    }

    @Test
    void changedTestCasesAreSystemErrorWithoutJudging() {
        long id = TestQueues.newSubmissionId();
        String code = FakeJudge.uniqueCode("old testset");

        // api가 시작할 때 읽은 해시. 그 뒤에 tests/를 고쳐서 워커가 지금 읽은 해시와 다르다.
        queues.sendRequest(new JudgeRequestMessage(id, "sum-two", "hash-before-the-tests-changed", code));

        JudgeResultMessage done = doneOf(queues.results(id, 2));
        assertThat(done.verdict()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(done.message()).contains("테스트케이스", "api 서버를 다시 시작");
        assertThat(done.failedCase()).isNull();
        assertThat(done.timeMs()).isNull();
        assertThat(fakeJudge.timesJudged(code)).isZero();
        awaitRequestQueueEmpty();
    }

    @Test
    void unknownProblemIsSystemErrorWithoutJudging() {
        long id = TestQueues.newSubmissionId();
        String code = FakeJudge.uniqueCode("unknown problem");

        queues.sendRequest(new JudgeRequestMessage(id, "no-such-problem", SUM_TWO_HASH, code));

        JudgeResultMessage done = doneOf(queues.results(id, 2));
        assertThat(done.verdict()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(done.message()).contains("문제를 찾을 수 없어요", "no-such-problem");
        assertThat(fakeJudge.timesJudged(code)).isZero();
        awaitRequestQueueEmpty();
    }

    @Test
    void judgingCutOffFromOutsideSendsNoResultAndIsJudgedAgainWithoutUsingUpDeliveries() {
        long id = TestQueues.newSubmissionId();
        String code = FakeJudge.uniqueCode("cut off");
        // 워커를 Ctrl+C로 끄면 채점이 이렇게 끊긴다. 배달 한도를 넘는 횟수만큼 끊겨도 DLQ로 가지 않고, 그다음에 채점된다.
        // 워커가 nack으로 돌려놓고, RabbitMQ 4는 nack을 배달 실패로 세지 않기 때문이다.
        fakeJudge.willReturn(code,
                FakeJudge.INTERRUPTED, FakeJudge.INTERRUPTED, FakeJudge.INTERRUPTED, FakeJudge.ACCEPTED);

        queues.sendRequest(new JudgeRequestMessage(id, "sum-two", SUM_TWO_HASH, code));

        List<JudgeResultMessage> results = queues.results(id, MAX_DELIVERIES + 2);
        assertThat(results).filteredOn(result -> result.status() == Status.JUDGING).hasSize(MAX_DELIVERIES + 1);
        // 끊긴 채점의 "채점이 중단됐어요."는 보내지 않는다. DONE은 끝까지 채점한 한 번뿐이다.
        assertThat(results).filteredOn(result -> result.status() == Status.DONE)
                .containsExactly(JudgeResultMessage.done(id, Verdict.AC, null, 1, null));
        queues.expectNoMoreResults(id, Duration.ofSeconds(1));
        assertThat(fakeJudge.timesJudged(code)).isEqualTo(MAX_DELIVERIES + 1);
        awaitRequestQueueEmpty();
    }

    @Test
    void whileTheWorkerShutsDownASystemErrorGoesBackToTheQueueButOtherVerdictsAreStillSent() throws Exception {
        long systemErrorId = TestQueues.newSubmissionId();
        long wrongAnswerId = TestQueues.newSubmissionId();
        List<Long> ids = List.of(systemErrorId, wrongAnswerId);
        String systemErrorCode = FakeJudge.uniqueCode("system error while shutting down");
        String wrongAnswerCode = FakeJudge.uniqueCode("wrong answer while shutting down");
        CountDownLatch release = new CountDownLatch(1);
        // 이 컨텍스트의 워커는 잠시 멈추고, 같은 RabbitMQ에 워커를 하나 더 띄워 두 요청을 맡긴 뒤 그 워커를 끈다.
        MessageListenerContainer worker = listenerRegistry.getListenerContainer("judgeRequests");
        worker.stop();
        ConfigurableApplicationContext shuttingDown = null;
        try {
            shuttingDown = startAnotherWorker();
            FakeJudge itsJudge = shuttingDown.getBean(FakeJudge.class);
            // 끄는 신호에 끊긴 줄 모르고 끝난 채점(runner가 인사하기 전에 docker start가 0으로 끝났다)과, 정상으로 끝난 채점.
            itsJudge.willWaitThenReturn(systemErrorCode, release, new JudgeResult(Verdict.SYSTEM_ERROR, null, null,
                    "채점 컨테이너를 시작하지 못했어요(docker 종료 코드 0): "));
            itsJudge.willWaitThenReturn(wrongAnswerCode, release, new JudgeResult(Verdict.WA, "02", 15, null));
            queues.sendRequest(new JudgeRequestMessage(systemErrorId, "sum-two", SUM_TWO_HASH, systemErrorCode));
            queues.sendRequest(new JudgeRequestMessage(wrongAnswerId, "sum-two", SUM_TWO_HASH, wrongAnswerCode));
            await().atMost(TestQueues.TIMEOUT).until(() ->
                    itsJudge.timesJudged(systemErrorCode) == 1 && itsJudge.timesJudged(wrongAnswerCode) == 1);

            // 끄기 시작한다. close()는 채점 중인 요청이 끝나기를 기다리므로 다른 스레드에서 부른다. Spring은 ContextClosedEvent를
            // 알린 다음에 consumer를 거둬들이므로, consumer가 없어진 것이 보이면 워커는 이미 끄는 중인 줄 안다. 그때 채점을 끝낸다.
            CompletableFuture<Void> closed = CompletableFuture.runAsync(shuttingDown::close);
            await().atMost(TestQueues.TIMEOUT).until(() -> queues.consumers(JudgeQueues.REQUEST) == 0);
            release.countDown();
            closed.get(TestQueues.TIMEOUT.toSeconds(), TimeUnit.SECONDS);

            // WA는 끄는 중에도 보내고 ack했다. SYSTEM_ERROR는 보내지 않고 요청을 큐에 돌려놓았다(ready 1).
            assertThat(queues.results(ids, 3)).containsExactlyInAnyOrder(
                    JudgeResultMessage.judging(systemErrorId),
                    JudgeResultMessage.judging(wrongAnswerId),
                    JudgeResultMessage.done(wrongAnswerId, Verdict.WA, "02", 15, null));
            queues.expectNoMoreResults(ids, Duration.ofSeconds(1));
            await().atMost(TestQueues.TIMEOUT)
                    .untilAsserted(() -> assertThat(queues.counts(JudgeQueues.REQUEST)).isEqualTo(new Counts(1, 0)));
        } finally {
            release.countDown(); // 위에서 실패해도 consumer 스레드를 붙잡아 두지 않는다
            if (shuttingDown != null) {
                shuttingDown.close();
            }
            worker.start();
        }

        // 다른 워커(다시 켠 이 컨텍스트의 워커)가 돌려놓은 요청을 받아 처음부터 채점한다. 이번에는 끄는 중이 아니다.
        assertThat(queues.results(systemErrorId, 2)).containsExactlyInAnyOrder(
                JudgeResultMessage.judging(systemErrorId),
                JudgeResultMessage.done(systemErrorId, Verdict.AC, null, 1, null));
        assertThat(fakeJudge.timesJudged(systemErrorCode)).isEqualTo(1);
        awaitRequestQueueEmpty();
    }

    @Test
    void requestWhoseJudgingKeepsFailingEndsInTheDeadLetterQueue() {
        long id = TestQueues.newSubmissionId();
        String code = FakeJudge.uniqueCode("keeps failing");
        fakeJudge.willThrow(code, new IllegalStateException("the judge broke"));
        JudgeRequestMessage request = new JudgeRequestMessage(id, "sum-two", SUM_TWO_HASH, code);

        queues.sendRequest(request);

        Message deadLetter = queues.receiveDeadLetter(body -> body.contains(code));
        // x-delivery-limit이 2라서, 처음 배달까지 세 번 실패하면 RabbitMQ가 judge.request.dlq로 옮긴다.
        assertThat(fakeJudge.timesJudged(code)).isEqualTo(MAX_DELIVERIES);
        assertThat(deadLetter.getMessageProperties().<String>getHeader("x-first-death-reason"))
                .isEqualTo("delivery_limit");
        // api는 DLQ에 온 요청을 읽어 그 제출을 SYSTEM_ERROR로 끝낸다. 본문은 보낸 그대로다.
        assertThat(TestQueues.PLAIN_JSON.readValue(deadLetter.getBody(), JudgeRequestMessage.class)).isEqualTo(request);
        assertThat(queues.results(id, MAX_DELIVERIES)).allMatch(result -> result.status() == Status.JUDGING);
        queues.expectNoMoreResults(id, Duration.ofSeconds(1));
    }

    @Test
    void requestIsNotAckedWhenTheResultCannotBeRouted() {
        long id = TestQueues.newSubmissionId();
        String code = FakeJudge.uniqueCode("result queue missing");
        // 누가 관리 화면에서 judge.result를 지웠다. RabbitMQ는 넣을 곳 없는 DONE을 버리면서도 confirm은 ack로 보낸다.
        rabbitAdmin.deleteQueue(JudgeQueues.RESULT);
        try {
            queues.sendRequest(new JudgeRequestMessage(id, "sum-two", SUM_TWO_HASH, code));

            // 워커는 mandatory로 돌려받은 DONE을 실패로 보고 요청을 ack하지 않는다. 결과가 사라졌는데 요청까지 지우면
            // 그 제출은 api를 다시 켜기 전까지 채점 중으로 남는다. 배달 한도를 넘긴 요청은 DLQ로 가고, api가 SYSTEM_ERROR로 끝낸다.
            Message deadLetter = queues.receiveDeadLetter(body -> body.contains(code));
            assertThat(fakeJudge.timesJudged(code)).isEqualTo(MAX_DELIVERIES);
            assertThat(deadLetter.getMessageProperties().<String>getHeader("x-first-death-reason"))
                    .isEqualTo("delivery_limit");
        } finally {
            rabbitAdmin.initialize(); // 지운 judge.result를 다시 선언한다
        }
    }

    @Test
    void requestThatIsNotJsonGoesStraightToTheDeadLetterQueue() {
        String garbage = "this is not json " + UUID.randomUUID();

        queues.sendRawRequest(garbage);

        // 다시 배달해도 읽을 수 없는 메시지다. Spring AMQP가 다시 넣지 않고 거절해서(requeue=false) 바로 DLQ로 간다.
        Message deadLetter = queues.receiveDeadLetter(body -> body.equals(garbage));
        assertThat(deadLetter.getMessageProperties().<String>getHeader("x-first-death-reason")).isEqualTo("rejected");
        awaitRequestQueueEmpty();
    }

    /**
     * 요청이 ack되어 큐에서 사라졌는지 본다. 숫자는 tick마다 새로 모이므로, 한 번 0이 보인 것만으로는 tick 전의 옛 값일 수
     * 있다. 그래서 tick 몇 번에 걸쳐 0이 이어지는지 본다(ack하지 않았다면 그사이 unacked 1이 보인다).
     */
    private void awaitRequestQueueEmpty() {
        await().atMost(TestQueues.TIMEOUT).during(Duration.ofMillis(600))
                .untilAsserted(() -> assertThat(queues.counts(JudgeQueues.REQUEST)).isEqualTo(new Counts(0, 0)));
    }

    private static JudgeResultMessage doneOf(List<JudgeResultMessage> results) {
        assertThat(results).filteredOn(result -> result.status() == Status.JUDGING).hasSize(1);
        return results.stream().filter(result -> result.status() == Status.DONE).findFirst().orElseThrow();
    }

    /** 이 컨텍스트와 같은 RabbitMQ에 붙는 워커를 하나 더 띄운다. 나머지 설정은 application.yml을 그대로 쓴다. */
    private ConfigurableApplicationContext startAnotherWorker() {
        return new SpringApplicationBuilder(AnotherWorker.class).run(
                "--spring.rabbitmq.host=" + rabbit.getHost(),
                "--spring.rabbitmq.port=" + rabbit.getAmqpPort(),
                "--spring.rabbitmq.username=" + rabbit.getAdminUsername(),
                "--spring.rabbitmq.password=" + rabbit.getAdminPassword(),
                "--app.problems.dir=" + WorkerIntegrationTest.PROBLEMS_FIXTURE_DIR,
                "--spring.main.banner-mode=off");
    }

    /**
     * 끄는 장면을 보려고 따로 띄우는 워커. 요청을 받아 채점하고 결과를 보내는 빈만 넣고, 채점은 자기 FakeJudge가 한다.
     * {@code @Configuration}은 붙이지 않는다. 테스트 클래스 안에 {@code @Configuration}이 있으면 Spring Boot가 이 테스트
     * 컨텍스트를 애플리케이션 설정 대신 그것으로 만든다.
     */
    @EnableAutoConfiguration
    @EnableConfigurationProperties({ProblemsProperties.class, JudgeProperties.class})
    @Import({RabbitConfiguration.class, JudgeRequestListener.class, JudgeResultPublisher.class, SubmissionJudger.class})
    static class AnotherWorker {

        @Bean
        FakeJudge fakeJudge() {
            return new FakeJudge();
        }
    }
}
