package com.codingbattle.api.submission;

import com.codingbattle.api.outbox.OutboxEventType;
import com.codingbattle.api.outbox.OutboxRepository;
import com.codingbattle.common.judge.JudgeRequestMessage;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 서버가 뜰 때, 그 전에 들어와 아직 끝나지 않은 제출(PENDING, JUDGING)의 채점 요청을 다시 보낸다. 1단계의
 * InterruptedSubmissionRecovery가 하던 일을 2단계 방식으로 잇는다.
 *
 * <p>왜 필요한가: 2단계에서 제출의 상태를 바꾸는 것은 RabbitMQ로 오가는 메시지뿐이다. 그런데 메시지가 RabbitMQ에서 사라질 수
 * 있다. RabbitMQ의 데이터를 새로 만들었거나(예: rabbitmq-data 볼륨을 지웠다), 큐의 인자를 바꾸려고 큐를 지웠거나, api가
 * 반영하지 못한 결과가 judge.result.dlq로 옮겨진 경우다. 아웃박스에는 그 요청을 이미 보냈다고 적혀 있어서(sent_at) 릴레이는
 * 다시 보내지 않는다. 1단계가 남긴 제출도 마찬가지다. 1단계는 꺼질 때 대기열에서 기다리던 제출을 PENDING으로 남겼고
 * (채점하는 도중에 죽으면 JUDGING으로 남았다), 다음에 뜰 때 그런 제출을 SYSTEM_ERROR로 끝냈다. 2단계에는 그 복구가 없고
 * 그 제출에는 아웃박스 행도 없다. 이런 제출은 PENDING이나 JUDGING에 영원히 머문다. 게다가 웹 화면은 그 문제에 낸 마지막
 * 제출이 끝나기를 기다리는 동안 새 제출을 받지 않으므로, 그 문제에는 다시 제출할 수도 없다.
 *
 * <p>하는 일. 둘을 한 트랜잭션으로 한다.
 * <ol>
 *   <li>끝나지 않은 제출의 채점 요청 행에서 sent_at을 지운다(이 서버가 뜨기 전에 보낸 행만). 릴레이가 다음 차례에 그 행을
 *       처음 저장한 그대로 다시 보낸다.</li>
 *   <li>채점 요청 행이 아예 없는, 끝나지 않은 제출(1단계가 남긴 제출)에는 행을 새로 적는다. 요청은 SubmissionService.submit처럼
 *       제출의 코드와 그 문제의 slug, 테스트셋 해시로 만든다.</li>
 * </ol>
 * 1단계처럼 SYSTEM_ERROR로 끝내지 않고 다시 보내는 것은, 코드가 DB에 남아 있어서 지금이라도 채점할 수 있기 때문이다.
 *
 * <p>대가: 아직 큐에 남아 있는 요청도 다시 보낸다. 예를 들어 워커를 끈 채로 api만 다시 켜면, judge.request에서 기다리던
 * 요청 옆에 같은 요청이 하나 더 들어간다(다시 켤 때마다 하나씩). 그 제출은 그만큼 더 채점되지만, api는 결과를 조건부
 * UPDATE로 받으므로 처음 반영한 결과만 남는다(SubmissionStatusUpdater). 잃는 것보다 두 번 보내는 쪽을 고르는 것으로,
 * 아웃박스 릴레이와 같은 선택(적어도 한 번, at-least-once)이다.
 *
 * <p>서버가 뜰 때 한 번만 돈다. 서버가 떠 있는 동안 메시지가 사라졌다면 api를 다시 켜면 된다. ApplicationReadyEvent는
 * ApplicationRunner가 모두 끝난 뒤에 나므로, ProblemSyncService가 problems/를 DB에 맞춘 다음에 돈다. 그래서 새로 적는
 * 요청에도 지금 문제 폴더의 테스트셋 해시가 들어간다. 여기서 예외가 나면(DB에 쓰지 못함 등) api가 뜨지 않는다.
 */
@Component
public class UnfinishedSubmissionResender {

    private static final Logger log = LoggerFactory.getLogger(UnfinishedSubmissionResender.class);

    private static final String JUDGE_REQUESTED = OutboxEventType.JUDGE_REQUESTED.name();

    /**
     * 이 서버가 뜨기 시작한 시각(이 빈을 만든 시각). 이보다 먼저 들어온 제출만 본다. 웹 서버와 릴레이는
     * ApplicationReadyEvent보다 먼저 일을 시작하는데, 그사이 들어온 제출의 요청은 릴레이가 이미 제대로 보내고 있다.
     * 그것까지 다시 보내면 쓸데없이 한 번 더 채점한다.
     *
     * <p>같은 까닭으로 sent_at도 이 시각보다 앞선 행만 다시 보낸다. 지난번에 꺼질 때 아직 보내지 못한 요청은 이번 릴레이가
     * 처음 차례에 보내고 sent_at을 지금 시각으로 적는다. 그 행까지 지우면 같은 요청이 곧바로 한 번 더 나간다. sent_at은
     * 릴레이가 이 JVM의 시계(Instant.now())로 적으므로, 이번 실행에서 보낸 행은 언제나 이 시각보다 뒤다.
     */
    private final Instant startedAt = Instant.now();

    private final JdbcClient jdbcClient;
    private final OutboxRepository outboxRepository;
    private final TransactionTemplate transactionTemplate;

    public UnfinishedSubmissionResender(
            JdbcClient jdbcClient, OutboxRepository outboxRepository, PlatformTransactionManager transactionManager) {
        this.jdbcClient = jdbcClient;
        this.outboxRepository = outboxRepository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        resend();
    }

    /**
     * 이 서버가 뜨기 전에 들어와 아직 끝나지 않은 제출의 채점 요청을 다시 보내게 한다. 실제로 보내는 일은 릴레이가 한다.
     * 요청 행이 없는 제출에만 행을 적으므로, 몇 번을 불러도 요청 행이 늘지 않는다.
     */
    public Result resend() {
        // 같은 클래스 안에서 부르면 @Transactional이 걸리지 않으므로(프록시를 거치지 않아서) TransactionTemplate을 쓴다.
        Result result = transactionTemplate.execute(
                status -> new Result(markSentRequestsUnsent(), addMissingRequests()));
        log.info("Re-sending judge requests of unfinished submissions: {} sent request(s) marked unsent again, "
                + "{} missing request(s) added", result.resent(), result.added());
        return result;
    }

    /**
     * 끝나지 않은 제출의, 이 서버가 뜨기 전에 보냈다고 적힌 채점 요청 행에서 sent_at을 지운다. 지운 행 수를 돌려준다.
     */
    private int markSentRequestsUnsent() {
        return jdbcClient.sql("""
                        UPDATE outbox_events o
                        JOIN submissions s ON s.id = o.aggregate_id
                        SET o.sent_at = NULL
                        WHERE o.type = :type AND o.sent_at IS NOT NULL AND o.sent_at < :startedAt
                          AND s.status <> 'DONE' AND s.submitted_at < :startedAt""")
                .param("type", JUDGE_REQUESTED)
                .param("startedAt", startedAt)
                .update();
    }

    /** 채점 요청 행이 없는, 끝나지 않은 제출마다 행을 적는다. 적은 행 수를 돌려준다. */
    private int addMissingRequests() {
        List<JudgeRequestMessage> requests = jdbcClient.sql("""
                        SELECT s.id, p.slug, p.testset_hash, s.code
                        FROM submissions s
                        JOIN problems p ON p.id = s.problem_id
                        WHERE s.status <> 'DONE' AND s.submitted_at < :startedAt
                          AND NOT EXISTS (
                              SELECT 1 FROM outbox_events o WHERE o.type = :type AND o.aggregate_id = s.id)
                        ORDER BY s.id""")
                .param("startedAt", startedAt)
                .param("type", JUDGE_REQUESTED)
                .query((rs, rowNum) -> new JudgeRequestMessage(
                        rs.getLong("id"), rs.getString("slug"), rs.getString("testset_hash"), rs.getString("code")))
                .list();
        Instant now = Instant.now();
        for (JudgeRequestMessage request : requests) {
            outboxRepository.append(OutboxEventType.JUDGE_REQUESTED, request.submissionId(), request, now);
        }
        return requests.size();
    }

    /**
     * @param resent 다시 보내게 한(sent_at을 지운) 채점 요청 행 수
     * @param added  요청 행이 없던 제출에 새로 적은 채점 요청 행 수
     */
    public record Result(int resent, int added) {
    }
}
