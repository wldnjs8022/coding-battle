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
import com.codingbattle.common.judge.JudgeRequestMessage;
import com.codingbattle.common.judge.JudgeResultMessage;
import com.codingbattle.common.judge.Verdict;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import tools.jackson.databind.json.JsonMapper;

/**
 * 서버가 뜰 때 끝나지 않은 제출의 채점 요청을 다시 보내는지 본다. 이전 실행이 남긴 상황(요청이 큐에서 사라진 제출, 1단계가
 * 남긴 제출, 끝난 제출)을 DB에 바로 만들어 두고 resend()를 직접 부른다(서버가 뜰 때 불리는지는
 * theResendRunsWhenTheServerIsReady가 본다). 다시 보낸 요청은 진짜 아웃박스 릴레이와 RabbitMQ를 거쳐 FakeWorker가 채점한다.
 * 이 테스트의 서버가 뜰 때도 resend()가 한 번 돌았지만, 그때는 DB가 비어 있어서 아무것도 하지 않았다.
 *
 * <p>resend()는 모든 제출을 보므로 다른 테스트가 남긴 제출도 함께 다룰 수 있다. 그래서 개수보다는 이 테스트가 넣은 제출이
 * 어떻게 됐는지를 본다.
 */
@IntegrationTest
class UnfinishedSubmissionResenderTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    /** 더 일어날 일이 없는지 지켜보는 시간. 릴레이는 0.5초마다 돈다. */
    private static final Duration QUIET_PERIOD = Duration.ofSeconds(1);

    /**
     * 이전 실행 때 들어온 제출의 제출 시각. resend()는 이 서버가 뜨기 전에 들어온 제출만 보므로, 이 테스트가 넣는 제출은 모두
     * 이 시각으로 넣는다.
     */
    private static final Instant BEFORE_THIS_START =
            Instant.now().minus(Duration.ofDays(1)).truncatedTo(ChronoUnit.SECONDS);

    @Autowired
    UnfinishedSubmissionResender resender;

    @Autowired
    SubmissionRepository submissionRepository;

    @Autowired
    SubmissionStatusUpdater statusUpdater;

    @Autowired
    UserService userService;

    @Autowired
    ProblemRepository problemRepository;

    @Autowired
    JdbcClient jdbcClient;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    FakeWorker fakeWorker;

    @Autowired
    SubmissionJudgedEvents judgedEvents;

    @Autowired
    ConfigurableApplicationContext context;

    private User user;
    private Problem sumTwo;
    private Problem maxNumber;

    @BeforeEach
    void setUp() {
        user = userService.findOrCreate("resend_tester");
        sumTwo = problemRepository.findBySlug("sum-two").orElseThrow();
        maxNumber = problemRepository.findBySlug("max-number").orElseThrow();
    }

    @Test
    void submissionsWhoseRequestWasLostAreJudgedAfterTheResend() {
        // 보냈다고 적어 두었지만 RabbitMQ에서 사라진 요청(예: RabbitMQ의 데이터를 새로 만들었다). 하나는 채점을 기다리다,
        // 하나는 채점하는 도중에(JUDGING) 사라졌다. 이대로는 릴레이가 다시 보내지 않아서 두 제출은 끝나지 않는다.
        String waitingCode = FakeWorker.uniqueCode("lost-while-pending");
        String judgingCode = FakeWorker.uniqueCode("lost-while-judging");
        fakeWorker.willFinish(waitingCode, Verdict.WA, "02", 12, "2번 테스트의 출력이 달라요.");
        long waiting = insert(sumTwo, waitingCode);
        long judging = insert(sumTwo, judgingCode);
        statusUpdater.startJudging(judging);
        long waitingRow = insertSentRequest(waiting, sumTwo, waitingCode);
        long judgingRow = insertSentRequest(judging, sumTwo, judgingCode);

        UnfinishedSubmissionResender.Result result = resender.resend();

        assertThat(result.resent()).isGreaterThanOrEqualTo(2);
        Submission waitingDone = awaitDone(waiting);
        assertThat(waitingDone.getVerdict()).isEqualTo(Verdict.WA);
        assertThat(waitingDone.getFailedCase()).isEqualTo("02");
        assertThat(awaitDone(judging).getVerdict()).isEqualTo(Verdict.AC);

        // 새 행을 만들지 않고 처음 행을 다시 보냈다. 보낸 뒤 sent_at을 새로 적었다(처음에는 created_at과 같았다).
        // 릴레이는 확인을 받은 뒤에 sent_at을 적으므로, 결과가 먼저 반영됐을 수 있어 잠깐 기다린다.
        assertThat(requestRows(waiting)).extracting(row -> row.get("id")).containsExactly(waitingRow);
        assertThat(requestRows(judging)).extracting(row -> row.get("id")).containsExactly(judgingRow);
        await().atMost(TIMEOUT).until(() -> sentAgain(waiting) && sentAgain(judging));
        // 워커가 받은 요청은 그 행에 저장해 둔 것 그대로다.
        assertThat(fakeWorker.deliveries(waitingCode)).singleElement().satisfies(delivery -> {
            assertThat(delivery.message().getMessageProperties().getMessageId()).isEqualTo("outbox-" + waitingRow);
            assertThat(delivery.request()).isEqualTo(requestOf(waiting));
        });
    }

    @Test
    void unfinishedSubmissionsWithoutARequestGetOneAndAreJudged() {
        // 1단계가 남긴 제출. 1단계에는 아웃박스가 없어서 채점 요청 행이 없다. 하나는 대기열에서 기다리다, 하나는 채점하는
        // 도중에(JUDGING) 서버가 꺼졌다.
        String waitingCode = FakeWorker.uniqueCode("stage1-pending");
        String judgingCode = FakeWorker.uniqueCode("stage1-judging");
        long waiting = insert(sumTwo, waitingCode);
        long judging = insert(maxNumber, judgingCode);
        statusUpdater.startJudging(judging);

        UnfinishedSubmissionResender.Result result = resender.resend();

        assertThat(result.added()).isGreaterThanOrEqualTo(2);
        // 요청은 SubmissionService.submit처럼 제출과 그 문제로 만들었다. 테스트셋 해시는 지금 DB에 있는 문제의 값이다.
        assertThat(requestOf(waiting))
                .isEqualTo(new JudgeRequestMessage(waiting, "sum-two", sumTwo.getTestsetHash(), waitingCode));
        assertThat(requestOf(judging))
                .isEqualTo(new JudgeRequestMessage(judging, "max-number", maxNumber.getTestsetHash(), judgingCode));
        // 릴레이가 보내고 워커가 채점해서 둘 다 끝났다.
        assertThat(awaitDone(waiting).getVerdict()).isEqualTo(Verdict.AC);
        assertThat(awaitDone(judging).getVerdict()).isEqualTo(Verdict.AC);
        assertThat(fakeWorker.deliveries(judgingCode)).extracting(FakeWorker.Delivery::request)
                .containsExactly(requestOf(judging));
    }

    @Test
    void finishedSubmissionsAreLeftAlone() {
        // 2단계에서 끝난 제출(보낸 요청 행이 있다)과 1단계에서 끝난 제출(요청 행이 없다).
        String withRequestCode = FakeWorker.uniqueCode("done-with-request");
        String withoutRequestCode = FakeWorker.uniqueCode("done-without-request");
        long withRequest = insert(sumTwo, withRequestCode);
        insertSentRequest(withRequest, sumTwo, withRequestCode);
        statusUpdater.finish(JudgeResultMessage.done(withRequest, Verdict.WA, "01", 5, null), BEFORE_THIS_START);
        long withoutRequest = insert(sumTwo, withoutRequestCode);
        statusUpdater.finish(JudgeResultMessage.done(withoutRequest, Verdict.TLE, "03", 1000, null), BEFORE_THIS_START);
        List<Map<String, Object>> rowsBefore = requestRows(withRequest);

        resender.resend();

        // 보낸 행은 그대로 두고(sent_at도 그대로), 행이 없는 제출에 새로 적지도 않는다. 그래서 워커에게 가는 요청이 없다.
        assertThat(requestRows(withRequest)).isEqualTo(rowsBefore);
        assertThat(requestRows(withoutRequest)).isEmpty();
        await().during(QUIET_PERIOD).atMost(QUIET_PERIOD.plus(TIMEOUT)).until(() ->
                fakeWorker.deliveryCount(withRequestCode) == 0 && fakeWorker.deliveryCount(withoutRequestCode) == 0);
        assertThat(find(withRequest).getVerdict()).isEqualTo(Verdict.WA);
        assertThat(find(withoutRequest).getVerdict()).isEqualTo(Verdict.TLE);
    }

    @Test
    void submissionsMadeAfterThisStartAreLeftToTheRelay() {
        // 이 서버가 뜬 뒤에 들어온 제출의 요청은 릴레이가 보내고 있다. 끝나지 않았어도 다시 보내거나 새로 적지 않는다.
        String withRequestCode = FakeWorker.uniqueCode("new-with-request");
        String withoutRequestCode = FakeWorker.uniqueCode("new-without-request");
        Instant now = Instant.now();
        long withRequest = submissionRepository.save(new Submission(user, sumTwo, withRequestCode, now)).getId();
        insertSentRequest(withRequest, sumTwo, withRequestCode, now);
        long withoutRequest = submissionRepository.save(new Submission(user, sumTwo, withoutRequestCode, now)).getId();
        List<Map<String, Object>> rowsBefore = requestRows(withRequest);

        resender.resend();

        assertThat(requestRows(withRequest)).isEqualTo(rowsBefore);
        assertThat(requestRows(withoutRequest)).isEmpty();
        assertThat(find(withRequest).getStatus()).isEqualTo(SubmissionStatus.PENDING);
        assertThat(find(withoutRequest).getStatus()).isEqualTo(SubmissionStatus.PENDING);
    }

    @Test
    void requestsTheRelaySentAfterThisStartAreNotSentAgain() {
        // 지난번에 꺼질 때 아직 보내지 못한 요청이다. 제출은 이 서버가 뜨기 전에 들어왔지만, 이번 릴레이가 처음 차례에 이미
        // 보내고 sent_at을 적었다(지금 시각). 이 행까지 다시 보내면 같은 요청이 곧바로 한 번 더 나간다.
        String code = FakeWorker.uniqueCode("sent-by-this-run");
        long id = insert(sumTwo, code);
        insertSentRequest(id, sumTwo, code, Instant.now());
        List<Map<String, Object>> rowsBefore = requestRows(id);

        resender.resend();

        // sent_at을 그대로 두므로 릴레이가 다시 보내지 않는다. 이 행은 실제로 RabbitMQ로 보내지 않았으니 워커에게 가는 것도 없다.
        assertThat(requestRows(id)).isEqualTo(rowsBefore);
        await().during(QUIET_PERIOD).atMost(QUIET_PERIOD.plus(TIMEOUT))
                .until(() -> fakeWorker.deliveryCount(code) == 0);
        assertThat(find(id).getStatus()).isEqualTo(SubmissionStatus.PENDING);
    }

    @Test
    void theResendRunsWhenTheServerIsReady() {
        // resend()를 직접 부르지 않고, 서버가 다 떴다는 이벤트(ApplicationReadyEvent)만 낸다. 실제로 서버가 뜰 때 Spring Boot가
        // 내는 것과 같은 이벤트다. 이 이벤트에 resend()가 붙어 있어야 1단계가 남긴 제출이 채점된다.
        String code = FakeWorker.uniqueCode("resend-on-ready");
        long id = insert(sumTwo, code);

        context.publishEvent(new ApplicationReadyEvent(new SpringApplication(), new String[0], context, Duration.ZERO));

        assertThat(requestOf(id)).isEqualTo(new JudgeRequestMessage(id, "sum-two", sumTwo.getTestsetHash(), code));
        assertThat(awaitDone(id).getVerdict()).isEqualTo(Verdict.AC);
    }

    @Test
    void runningItAgainAddsNoSecondRequest() {
        // 두 번째로 부를 때도 제출이 끝나지 않은 채로 있도록, 워커가 채점을 시작하지 못하게 붙잡아 둔다.
        String code = FakeWorker.uniqueCode("resend-twice");
        CountDownLatch release = new CountDownLatch(1);
        fakeWorker.holdBeforeJudging(code, release);
        long id = insert(sumTwo, code);
        try {
            resender.resend();
            UnfinishedSubmissionResender.Result second = resender.resend();

            // 처음 부를 때 적은 행이 있으므로 또 적지 않는다.
            assertThat(second.added()).isZero();
            assertThat(requestRows(id)).hasSize(1);
            assertThat(find(id).getStatus()).isEqualTo(SubmissionStatus.PENDING);
        } finally {
            release.countDown();
        }

        // 두 번째로 부를 때 릴레이가 그 행을 이미 보낸 뒤였다면 sent_at이 지워져 요청이 한 번 더 갔을 수 있다. 그래도 결과는
        // 조건부 UPDATE로 받으므로 한 번만 반영된다.
        assertThat(awaitDone(id).getVerdict()).isEqualTo(Verdict.AC);
        await().during(QUIET_PERIOD).atMost(QUIET_PERIOD.plus(TIMEOUT))
                .untilAsserted(() -> assertThat(judgedEvents.of(id)).containsExactly(Verdict.AC));
    }

    /** 이전 실행 때 들어온 것처럼 제출 시각을 이 서버가 뜨기 전으로 해서 PENDING 제출을 DB에 바로 넣는다. 아웃박스 행은 없다. */
    private long insert(Problem problem, String code) {
        return submissionRepository.save(new Submission(user, problem, code, BEFORE_THIS_START)).getId();
    }

    /** 이전 실행 때 적고 보냈다고 표시한 채점 요청 행을 넣는다. 행 id를 돌려준다. */
    private long insertSentRequest(long submissionId, Problem problem, String code) {
        return insertSentRequest(submissionId, problem, code, BEFORE_THIS_START);
    }

    /**
     * 보냈다고 적힌 채점 요청 행을 넣는다. 실제로는 RabbitMQ로 보내지 않았으므로 큐에서 사라진 요청과 같다. created_at과
     * sent_at은 둘 다 at이다. 행 id를 돌려준다.
     */
    private long insertSentRequest(long submissionId, Problem problem, String code, Instant at) {
        JudgeRequestMessage request =
                new JudgeRequestMessage(submissionId, problem.getSlug(), problem.getTestsetHash(), code);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcClient.sql("""
                        INSERT INTO outbox_events (aggregate_id, type, payload, created_at, sent_at)
                        VALUES (:aggregateId, 'JUDGE_REQUESTED', :payload, :at, :at)""")
                .param("aggregateId", submissionId)
                .param("payload", jsonMapper.writeValueAsString(request))
                .param("at", at)
                .update(keyHolder);
        return keyHolder.getKey().longValue();
    }

    /** 이 제출의 채점 요청 행. id 순서대로다. */
    private List<Map<String, Object>> requestRows(long submissionId) {
        return jdbcClient.sql("""
                        SELECT id, payload, created_at, sent_at FROM outbox_events
                        WHERE type = 'JUDGE_REQUESTED' AND aggregate_id = :id
                        ORDER BY id""")
                .param("id", submissionId)
                .query()
                .listOfRows();
    }

    /** 이 제출의 채점 요청. 행은 하나여야 한다. */
    private JudgeRequestMessage requestOf(long submissionId) {
        List<Map<String, Object>> rows = requestRows(submissionId);
        assertThat(rows).hasSize(1);
        return jsonMapper.readValue((String) rows.getFirst().get("payload"), JudgeRequestMessage.class);
    }

    /** 처음 넣을 때 created_at과 같던 sent_at이 그 뒤의 시각으로 바뀌었는지. 릴레이가 다시 보냈다는 뜻이다. */
    private boolean sentAgain(long submissionId) {
        Map<String, Object> row = requestRows(submissionId).getFirst();
        LocalDateTime sentAt = (LocalDateTime) row.get("sent_at");
        return sentAt != null && sentAt.isAfter((LocalDateTime) row.get("created_at"));
    }

    private Submission find(long id) {
        return submissionRepository.findById(id).orElseThrow();
    }

    private Submission awaitDone(long id) {
        return await().atMost(TIMEOUT)
                .until(() -> find(id), submission -> submission.getStatus() == SubmissionStatus.DONE);
    }
}
