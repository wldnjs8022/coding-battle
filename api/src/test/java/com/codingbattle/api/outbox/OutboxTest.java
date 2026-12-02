package com.codingbattle.api.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.codingbattle.api.FakeWorker;
import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.PublishFaults;
import com.codingbattle.api.problem.ProblemRepository;
import com.codingbattle.api.submission.SubmissionService;
import com.codingbattle.api.submission.SubmitRequest;
import com.codingbattle.api.user.UserService;
import com.codingbattle.common.judge.JudgeRequestMessage;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 제출할 때 채점 요청이 아웃박스에 함께 저장되는지, 릴레이가 그 요청을 RabbitMQ로 보내고 받았다는 확인을 받은 뒤에만
 * sent_at을 적는지 확인한다. 아웃박스 릴레이와 RabbitMQ는 진짜이고, 요청은 FakeWorker가 받는다.
 */
@IntegrationTest
class OutboxTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final Duration QUIET_PERIOD = Duration.ofMillis(500);
    private static final String SLUG = "sum-two";

    @Autowired
    SubmissionService submissionService;

    @Autowired
    UserService userService;

    @Autowired
    ProblemRepository problemRepository;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    FakeWorker fakeWorker;

    @Autowired
    PublishFaults publishFaults;

    @Autowired
    OutboxRepository outboxRepository;

    private long userId;

    @BeforeEach
    void setUp() {
        userId = userService.findOrCreate("outbox_tester").getId();
    }

    @Test
    void submissionAndItsJudgeRequestAreSavedTogetherOrNotAtAll() {
        String rolledBack = FakeWorker.uniqueCode("rolled-back");
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            submissionService.submit(userId, new SubmitRequest(SLUG, rolledBack));
            status.setRollbackOnly();
        });
        String committed = FakeWorker.uniqueCode("committed");
        long id = submit(committed);

        // 롤백한 제출은 제출도 채점 요청도 남지 않는다. 그래서 RabbitMQ로 나가지도 않는다.
        assertThat(countSubmissions(rolledBack)).isZero();
        assertThat(countOutboxRows(rolledBack)).isZero();
        // 커밋한 제출은 둘 다 남는다.
        assertThat(countSubmissions(committed)).isOne();
        assertThat(countOutboxRows(committed)).isOne();
        assertThat(outboxRowOf(id)).containsEntry("type", "JUDGE_REQUESTED");

        await().atMost(TIMEOUT).until(() -> fakeWorker.deliveryCount(committed) == 1);
        await().during(QUIET_PERIOD).atMost(QUIET_PERIOD.plusSeconds(1)).until(() -> fakeWorker.deliveryCount(rolledBack) == 0);
    }

    @Test
    void outboxRowCannotBeWrittenOutsideATransaction() {
        // 업무 데이터와 따로 저장하면 둘 중 하나만 남을 수 있다. 그런 코드를 짜면 바로 실패한다(MANDATORY).
        assertThatThrownBy(() -> outboxRepository.append(OutboxEventType.JUDGE_REQUESTED, 1, Map.of(), Instant.now()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void judgeRequestHoldsExactlyWhatTheWorkerNeeds() {
        String code = FakeWorker.uniqueCode("payload") + "\n// 한글과 \"따옴표\"도 그대로";

        long id = submit(code);

        JsonNode payload = jsonMapper.readTree((String) outboxRowOf(id).get("payload"));
        assertThat(payload.propertyNames()).containsExactlyInAnyOrder("submissionId", "problemSlug", "testsetHash", "code");
        String testsetHash = problemRepository.findBySlug(SLUG).orElseThrow().getTestsetHash();
        assertThat(jsonMapper.treeToValue(payload, JudgeRequestMessage.class))
                .isEqualTo(new JudgeRequestMessage(id, SLUG, testsetHash, code));
    }

    @Test
    void relaySendsTheStoredPayloadAsIsAndMarksTheRowSentAfterTheConfirm() {
        String code = FakeWorker.uniqueCode("relayed");

        long id = submit(code);

        await().atMost(TIMEOUT).until(() -> outboxRowOf(id).get("sent_at") != null);
        Map<String, Object> row = outboxRowOf(id);
        assertThat((LocalDateTime) row.get("sent_at")).isAfterOrEqualTo((LocalDateTime) row.get("created_at"));

        await().atMost(TIMEOUT).until(() -> fakeWorker.deliveryCount(code) == 1);
        FakeWorker.Delivery delivery = fakeWorker.deliveries(code).getFirst();
        // 본문은 DB에 저장된 JSON 그대로다. 타입을 알리는 헤더(__TypeId__) 없이 content_type만으로 읽힌다.
        assertThat(new String(delivery.message().getBody(), StandardCharsets.UTF_8)).isEqualTo(row.get("payload"));
        MessageProperties properties = delivery.message().getMessageProperties();
        assertThat(properties.getContentType()).isEqualTo("application/json");
        assertThat(properties.getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(properties.getMessageId()).isEqualTo("outbox-" + row.get("id"));
        assertThat(properties.getHeaders()).doesNotContainKey("__TypeId__");
        assertThat(delivery.request().submissionId()).isEqualTo(id);
    }

    @Test
    void requestThatCannotBeSentStaysUnsentAndGoesOutLater() {
        // 이 표시가 든 요청은 RabbitMQ로 보내려 할 때마다 예외가 난다. 이 메시지만 보내지 못하는 것처럼 꾸몄다. RabbitMQ에
        // 닿지 못할 때는 릴레이가 이번 차례를 멈추고 잠시 쉬는데, 그쪽은 OutboxRelayTest가 본다.
        String marker = UUID.randomUUID().toString();
        String failing = "public class Main { } // publish fails " + marker;
        publishFaults.failWhileBodyContains(marker);
        long failingId;
        try {
            failingId = submit(failing);
            String other = FakeWorker.uniqueCode("sent-meanwhile");
            long otherId = submit(other);

            // 릴레이는 실패한 행을 그대로 두고 다음 차례마다 다시 보낸다. 그사이 다른 요청은 막히지 않고 나간다.
            await().atMost(TIMEOUT).until(() -> publishFaults.failedAttempts(marker) >= 2);
            await().atMost(TIMEOUT).until(() -> outboxRowOf(otherId).get("sent_at") != null);
            assertThat(outboxRowOf(failingId).get("sent_at")).isNull();
            assertThat(fakeWorker.deliveryCount(failing)).isZero();
        } finally {
            publishFaults.stopFailing(marker);
        }

        // 다시 보낼 수 있게 되면 다음 차례에 나가고, 한 번만 배달된다.
        await().atMost(TIMEOUT).until(() -> outboxRowOf(failingId).get("sent_at") != null);
        await().atMost(TIMEOUT).until(() -> fakeWorker.deliveryCount(failing) == 1);
        await().during(QUIET_PERIOD).atMost(QUIET_PERIOD.plusSeconds(1)).until(() -> fakeWorker.deliveryCount(failing) == 1);
    }

    private long submit(String code) {
        return submissionService.submit(userId, new SubmitRequest(SLUG, code)).id();
    }

    private Map<String, Object> outboxRowOf(long submissionId) {
        return jdbcTemplate.queryForMap(
                "SELECT id, type, payload, created_at, sent_at FROM outbox_events WHERE aggregate_id = ?", submissionId);
    }

    private int countSubmissions(String code) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submissions WHERE code = ?", Integer.class, code);
    }

    private int countOutboxRows(String code) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE payload->>'$.code' = ?", Integer.class, code);
    }
}
