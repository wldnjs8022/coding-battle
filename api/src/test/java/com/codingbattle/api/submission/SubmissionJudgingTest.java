package com.codingbattle.api.submission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.codingbattle.api.FakeWorker;
import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.SubmissionJudgedEvents;
import com.codingbattle.api.problem.Problem;
import com.codingbattle.api.problem.ProblemRepository;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserService;
import com.codingbattle.common.judge.JudgeQueues;
import com.codingbattle.common.judge.JudgeResultMessage;
import com.codingbattle.common.judge.Verdict;
import com.rabbitmq.client.AMQP;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 채점 소식이 큐를 거쳐 제출에 반영되는 과정을 확인한다. 같은 결과가 두 번 와도, 순서가 뒤바뀌어 와도 한 번만 반영되는지,
 * 반영을 마친 뒤에야 ack하는지, 읽을 수 없는 소식과 반영하지 못한 소식이 judge.result.dlq로 가는지, 계속 실패하는 채점
 * 요청이 judge.request.dlq를 거쳐 SYSTEM_ERROR로 끝나는지.
 *
 * <p>결과 소식은 대개 테스트가 judge.result에 직접 넣는다. 그 제출은 아웃박스를 거치지 않고 DB에 바로 넣어서, FakeWorker가
 * 끼어들어 결과를 따로 보내지 않게 한다.
 */
@IntegrationTest
class SubmissionJudgingTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    /** 더 일어날 일이 없는지 지켜보는 시간. */
    private static final Duration QUIET_PERIOD = Duration.ofMillis(500);

    @Autowired
    SubmissionService submissionService;

    @Autowired
    SubmissionRepository submissionRepository;

    @Autowired
    SubmissionStatusUpdater statusUpdater;

    @Autowired
    UserService userService;

    @Autowired
    ProblemRepository problemRepository;

    @Autowired
    RabbitTemplate rabbitTemplate;

    @Autowired
    FakeWorker fakeWorker;

    @Autowired
    SubmissionJudgedEvents judgedEvents;

    private User user;
    private Problem problem;

    @BeforeEach
    void setUp() {
        user = userService.findOrCreate("judging_tester");
        problem = problemRepository.findBySlug("sum-two").orElseThrow();
    }

    @Test
    void conditionalUpdatesNeverOverwriteAFinishedSubmission() {
        long id = insert(FakeWorker.uniqueCode("conditional"));
        JudgeResultMessage first = JudgeResultMessage.done(id, Verdict.WA, "02", 15, "처음 결과");
        Instant firstJudgedAt = Instant.parse("2026-12-01T03:00:00Z");

        assertThat(statusUpdater.startJudging(id)).isTrue();
        assertThat(statusUpdater.startJudging(id)).isFalse();
        assertThat(statusUpdater.finish(first, firstJudgedAt)).isTrue();
        // 같은 제출의 결과가 한 번 더 와도(큐가 두 번 배달해도) 처음 결과가 남는다.
        assertThat(statusUpdater.finish(JudgeResultMessage.done(id, Verdict.AC, null, 3, null), Instant.now())).isFalse();
        // 늦게 온 JUDGING은 끝난 제출을 되돌리지 못한다.
        assertThat(statusUpdater.startJudging(id)).isFalse();

        Submission saved = find(id);
        assertThat(saved.getStatus()).isEqualTo(SubmissionStatus.DONE);
        assertThat(saved.getVerdict()).isEqualTo(Verdict.WA);
        assertThat(saved.getFailedCase()).isEqualTo("02");
        assertThat(saved.getTimeMs()).isEqualTo(15);
        assertThat(saved.getMessage()).isEqualTo("처음 결과");
        assertThat(saved.getJudgedAt()).isEqualTo(firstJudgedAt);
    }

    @Test
    void doneArrivingBeforeJudgingStillFinishesTheSubmission() {
        // 두 소식의 순서는 바뀌어 올 수 있다. JUDGING을 기다리지 않고 PENDING에서 바로 DONE이 된다.
        long id = insert(FakeWorker.uniqueCode("done-first"));

        assertThat(statusUpdater.finish(JudgeResultMessage.done(id, Verdict.AC, null, 8, null), Instant.now())).isTrue();
        assertThat(statusUpdater.startJudging(id)).isFalse();

        assertThat(find(id).getStatus()).isEqualTo(SubmissionStatus.DONE);
        assertThat(find(id).getVerdict()).isEqualTo(Verdict.AC);
    }

    @Test
    void theSameResultDeliveredTwiceIsAppliedOnce() {
        long id = insert(FakeWorker.uniqueCode("duplicate"));

        publishResult(JudgeResultMessage.judging(id));
        publishResult(JudgeResultMessage.done(id, Verdict.WA, "03", 120, "3번 테스트의 출력이 달라요."));
        Submission first = awaitDone(id);

        // 워커가 결과를 보낸 뒤 ack하기 전에 죽으면 다시 채점해서 결과를 또 보낸다. 다른 결과로 와도 처음 결과가 남는다.
        publishResult(JudgeResultMessage.judging(id));
        publishResult(JudgeResultMessage.done(id, Verdict.AC, null, 7, null));
        awaitEarlierResultsHandled();

        Submission after = find(id);
        assertThat(after.getVerdict()).isEqualTo(Verdict.WA);
        assertThat(after.getFailedCase()).isEqualTo("03");
        assertThat(after.getTimeMs()).isEqualTo(120);
        assertThat(after.getMessage()).isEqualTo("3번 테스트의 출력이 달라요.");
        assertThat(after.getJudgedAt()).isEqualTo(first.getJudgedAt());
        // 반영은 한 번이다. 3단계가 점수를 매길 이벤트도 한 번만 났다.
        assertThat(judgedEvents.publishedCount(id)).isOne();
        assertThat(judgedEvents.of(id)).containsExactly(Verdict.WA);
    }

    @Test
    void judgingThatArrivesAfterDoneDoesNotReopenTheSubmission() {
        long id = insert(FakeWorker.uniqueCode("late-judging"));

        publishResult(JudgeResultMessage.done(id, Verdict.AC, null, 5, null));
        awaitDone(id);
        publishResult(JudgeResultMessage.judging(id));
        awaitEarlierResultsHandled();

        assertThat(find(id).getStatus()).isEqualTo(SubmissionStatus.DONE);
        assertThat(judgedEvents.of(id)).containsExactly(Verdict.AC);
    }

    @Test
    void handWrittenResultWithOnlyAContentTypeIsApplied() {
        // 관리 화면(http://localhost:15672)의 Publish message처럼 content_type 하나만 붙여 보낸다. Spring이 붙이는
        // __TypeId__ 헤더가 없어도 리스너가 매개변수 타입으로 읽는다.
        long id = insert(FakeWorker.uniqueCode("hand-written"));
        String json = """
                {"submissionId": %d, "status": "DONE", "verdict": "RE", "failedCase": "02", "timeMs": 31,
                 "message": "Exception in thread \\"main\\" java.lang.ArithmeticException"}
                """.formatted(id);

        publishRaw(JudgeQueues.RESULT, json);

        Submission done = awaitDone(id);
        assertThat(done.getVerdict()).isEqualTo(Verdict.RE);
        assertThat(done.getFailedCase()).isEqualTo("02");
        assertThat(done.getTimeMs()).isEqualTo(31);
        assertThat(done.getMessage()).isEqualTo("Exception in thread \"main\" java.lang.ArithmeticException");
        // 커밋 뒤에 받는 쪽은 리스너 스레드가 커밋을 마친 다음에 불린다. DONE이 DB에 보인 직후라면 아직 불리기 전일 수 있다.
        await().atMost(TIMEOUT).untilAsserted(() -> assertThat(judgedEvents.of(id)).containsExactly(Verdict.RE));
    }

    @Test
    void resultIsAcknowledgedOnlyAfterItHasBeenApplied() {
        // 이벤트를 받은 쪽(3단계의 점수 계산)이 처음 한 번 실패하게 한다.
        long id = insert(FakeWorker.uniqueCode("ack-after-apply"));
        judgedEvents.failOnceWhenJudged(id);

        publishResult(JudgeResultMessage.done(id, Verdict.TLE, "04", 1000, null));

        // 처음 배달: UPDATE까지 했지만 리스너가 예외로 끝나 롤백됐다. ack하지 않았으므로 메시지는 큐로 돌아갔다.
        // 두 번째 배달: 다시 반영했고, 메서드가 정상으로 끝나 ack했다. 그 뒤로는 다시 오지 않는다.
        Submission done = awaitDone(id);
        assertThat(done.getVerdict()).isEqualTo(Verdict.TLE);
        await().during(QUIET_PERIOD).atMost(QUIET_PERIOD.plus(TIMEOUT)).until(() -> judgedEvents.publishedCount(id) == 2);
        assertThat(judgedEvents.of(id)).containsExactly(Verdict.TLE);
    }

    @Test
    void resultThatCannotBeSavedIsRetriedUntilTheDeliveryLimitThenDeadLettered() {
        // failed_case 열은 VARCHAR(8)이다. MySQL은 더 긴 값을 거절하므로(strict 모드) 리스너가 매번 예외를 던진다.
        long id = insert(FakeWorker.uniqueCode("cannot-save"));

        publishResult(JudgeResultMessage.done(id, Verdict.WA, "123456789", 5, null));

        // 예외가 날 때마다 메시지는 큐로 돌아가 다시 배달됐다. 배달 한도(10)를 넘긴 11번째 실패에서 RabbitMQ가 DLQ로 옮겼다.
        Message deadLetter = awaitDeadLetter(JudgeQueues.RESULT_DLQ, "\"submissionId\":" + id + ",");
        assertThat(onlyDeath(deadLetter))
                .containsEntry("queue", JudgeQueues.RESULT)
                .containsEntry("reason", "delivery_limit");
        assertThat(failedDeliveries(deadLetter)).isEqualTo(JudgeQueues.RESULT_DELIVERY_LIMIT + 1);
        assertThat(find(id).getStatus()).isEqualTo(SubmissionStatus.PENDING);
        assertThat(judgedEvents.publishedCount(id)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "이건 JSON이 아니다 (submission %d)",
            "{\"submissionId\": %d, \"status\": \"DONE\"}"})
    void unreadableResultIsDeadLetteredWithoutRetries(String template) {
        // 두 번째는 JSON이지만 계약에 맞지 않는다(DONE인데 verdict가 없다). 몇 번을 다시 받아도 읽을 수 없다.
        long id = insert(FakeWorker.uniqueCode("unreadable"));
        String body = template.formatted(id);

        publishRaw(JudgeQueues.RESULT, body);

        // 다시 넣지 않고 바로 거절했다(reason=rejected, 실패 한 번). 다시 넣었다면 배달 한도를 넘긴 뒤에야 옮겨졌다.
        Message deadLetter = awaitDeadLetter(JudgeQueues.RESULT_DLQ, body);
        assertThat(onlyDeath(deadLetter))
                .containsEntry("queue", JudgeQueues.RESULT)
                .containsEntry("reason", "rejected");
        assertThat(failedDeliveries(deadLetter)).isOne();
        assertThat(find(id).getStatus()).isEqualTo(SubmissionStatus.PENDING);
    }

    @Test
    void requestThatKeepsFailingIsDeadLetteredAfterThreeDeliveriesAndEndsAsSystemError() {
        // 이 코드의 요청을 받으면 FakeWorker는 JUDGING만 보내고 reject(requeue=true)로 돌려보낸다(채점을 끝내지 못하는 워커).
        String code = FakeWorker.uniqueCode("poison");
        fakeWorker.alwaysRequeue(code);

        long id = submissionService.submit(user.getId(), new SubmitRequest(problem.getSlug(), code)).id();

        Submission done = awaitDone(id);
        assertThat(done.getVerdict()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(done.getMessage()).isEqualTo("채점을 여러 번 시도했지만 끝내지 못했어요. 다시 제출해 주세요.");
        assertThat(done.getFailedCase()).isNull();
        assertThat(done.getTimeMs()).isNull();
        assertThat(done.getJudgedAt()).isNotNull();
        // 처음 배달까지 모두 3번 받았고, DLQ로 옮겨진 뒤로는 더 오지 않는다. 다시 배달된 메시지에는 RabbitMQ가 앞서 실패한
        // 횟수(x-delivery-count)를 적어 준다.
        await().during(QUIET_PERIOD).atMost(QUIET_PERIOD.plus(TIMEOUT)).until(() -> fakeWorker.deliveryCount(code) == 3);
        assertThat(fakeWorker.deliveries(code))
                .extracting(delivery -> failedDeliveries(delivery.message()))
                .containsExactly(0, 1, 2);
        assertThat(judgedEvents.of(id)).containsExactly(Verdict.SYSTEM_ERROR);
    }

    /** 아웃박스와 워커를 거치지 않고 PENDING 제출을 DB에 바로 넣는다. */
    private long insert(String code) {
        return submissionRepository.save(new Submission(user, problem, code, Instant.now())).getId();
    }

    private Submission find(long id) {
        return submissionRepository.findById(id).orElseThrow();
    }

    private Submission awaitDone(long id) {
        return await().atMost(TIMEOUT).until(() -> find(id), submission -> submission.getStatus() == SubmissionStatus.DONE);
    }

    /** 워커처럼 채점 소식을 JSON으로 judge.result에 넣는다. */
    private void publishResult(JudgeResultMessage result) {
        rabbitTemplate.convertAndSend("", JudgeQueues.RESULT, result);
    }

    /** content_type 하나만 붙인 메시지를 넣는다. Spring의 변환기를 거치지 않으므로 다른 헤더는 없다. */
    private void publishRaw(String queue, String body) {
        AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder().contentType("application/json").build();
        rabbitTemplate.execute(channel -> {
            channel.basicPublish("", queue, properties, body.getBytes(StandardCharsets.UTF_8));
            return null;
        });
    }

    /**
     * 앞서 넣은 결과 소식이 모두 처리될 때까지 기다린다. 결과 리스너는 소비자 하나가 받은 순서대로 처리하므로(기본값),
     * 뒤에 넣은 표시용 소식이 반영됐다면 그 앞의 소식은 이미 처리가 끝났다.
     */
    private void awaitEarlierResultsHandled() {
        long marker = insert(FakeWorker.uniqueCode("marker"));
        publishResult(JudgeResultMessage.judging(marker));
        await().atMost(TIMEOUT).until(() -> find(marker).getStatus() == SubmissionStatus.JUDGING);
    }

    /** queue에서 본문에 bodyPart가 든 메시지를 꺼낸다. 다른 테스트가 남긴 메시지는 꺼내서 버린다. */
    private Message awaitDeadLetter(String queue, String bodyPart) {
        return await().atMost(TIMEOUT).until(() -> {
            Message message = rabbitTemplate.receive(queue, 200);
            if (message == null || !new String(message.getBody(), StandardCharsets.UTF_8).contains(bodyPart)) {
                return null;
            }
            return message;
        }, message -> message != null);
    }

    /** RabbitMQ가 메시지를 데드레터로 옮기며 남긴 기록(x-death). 한 번 옮겼으므로 하나다. */
    private static Map<String, Object> onlyDeath(Message deadLetter) {
        List<Map<String, ?>> deaths = deadLetter.getMessageProperties().getXDeathHeader();
        assertThat(deaths).hasSize(1);
        return new HashMap<>(deaths.getFirst());
    }

    /** 이 메시지가 앞서 배달됐다가 실패하고 돌아온 횟수(quorum queue가 붙이는 x-delivery-count). 처음 배달이면 0이다. */
    private static int failedDeliveries(Message message) {
        Number count = message.getMessageProperties().getHeader("x-delivery-count");
        return count == null ? 0 : count.intValue();
    }
}
