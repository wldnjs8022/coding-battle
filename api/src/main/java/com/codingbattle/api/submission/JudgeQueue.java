package com.codingbattle.api.submission;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 저장된 제출을 채점 스레드에 넘기는 대기열. 1단계에서는 api 프로세스 안의 스레드가 채점하고,
 * 2단계에서 RabbitMQ와 judge-worker로 바뀐다.
 */
@Component
public class JudgeQueue {

    private static final Logger log = LoggerFactory.getLogger(JudgeQueue.class);

    static final String QUEUE_FULL_MESSAGE = "채점 대기열이 가득 찼어요. 잠시 후 다시 제출해 주세요.";

    /** 서버가 꺼질 때 하던 채점이 끝나기를 기다려 주는 최대 시간. 채점 하나는 보통 1~10초 걸린다. */
    private static final Duration SHUTDOWN_TIMEOUT = Duration.ofSeconds(30);

    /** 그래도 끝나지 않아 인터럽트한 채점이 컨테이너를 지우고 결과를 쓰기를 기다리는 시간. */
    private static final Duration INTERRUPTED_CLEANUP_TIMEOUT = Duration.ofSeconds(10);

    private final SubmissionJudger submissionJudger;
    private final SubmissionStatusUpdater statusUpdater;
    private final ThreadPoolExecutor executor;

    public JudgeQueue(
            JudgeProperties judgeProperties,
            SubmissionJudger submissionJudger,
            SubmissionStatusUpdater statusUpdater) {
        this.submissionJudger = submissionJudger;
        this.statusUpdater = statusUpdater;
        // 스레드 수와 대기열 크기가 정해진 스레드 풀. 스레드가 모두 바쁘고 대기열도 가득 차면 execute()가
        // RejectedExecutionException을 던진다. 대기열에 끝이 없으면 제출이 몰릴 때 기다리는 시간과 메모리가 끝없이 는다.
        this.executor = new ThreadPoolExecutor(
                judgeProperties.concurrency(), judgeProperties.concurrency(),
                0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(judgeProperties.queueCapacity()),
                Thread.ofPlatform().name("judge-", 1).factory());
    }

    /**
     * 제출을 저장한 트랜잭션이 커밋된 뒤에 채점 스레드에 넘긴다.
     *
     * <p>커밋 전에 넘기면 채점 스레드가 아직 커밋되지 않은 행을 다루게 된다. 다른 트랜잭션이라 그 행이 보이지 않거나
     * 잠금이 풀릴 때까지 기다려야 하고, 저장한 트랜잭션이 롤백되면 있지도 않은 제출을 채점하게 된다.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onSubmissionCreated(SubmissionCreatedEvent event) {
        long submissionId = event.submissionId();
        try {
            executor.execute(() -> judge(submissionId));
        } catch (RejectedExecutionException e) {
            log.warn("Judge queue is full; submission {} ends as SYSTEM_ERROR", submissionId);
            // 여기서 바로 UPDATE하지 않는다. 이 메서드는 커밋 직후에 불리지만, 요청 스레드는 방금 커밋한 트랜잭션의 DB 커넥션을
            // 이 메서드가 끝날 때까지 쥐고 있다(트랜잭션 정리는 그다음이다). 여기서 새 트랜잭션을 열면 커넥션을 하나 더 빌려야
            // 한다. 대기열이 가득 찬 제출이 커넥션 풀의 크기만큼 한꺼번에 오면, 모두 커넥션을 하나씩 쥔 채 하나를 더 기다리며
            // 함께 멈춘다. 30초 뒤 커넥션 대기를 포기한 제출은 SYSTEM_ERROR가 되지 못하고 PENDING으로 남는다.
            // 그래서 커넥션을 쥐고 있지 않은 새 스레드에 맡긴다. 하는 일이 UPDATE 하나라서 만들기 싼 가상 스레드를 쓴다.
            Thread.ofVirtual().name("judge-queue-full-" + submissionId).start(() -> failQueueFull(submissionId));
        }
    }

    private void judge(long submissionId) {
        try {
            submissionJudger.judge(submissionId);
        } catch (RuntimeException e) {
            // 결과를 DB에 쓰지 못했을 때 등. 제출은 PENDING이나 JUDGING으로 남고, 서버가 다시 뜰 때 복구가 끝낸다.
            log.error("Could not judge submission {}", submissionId, e);
        }
    }

    private void failQueueFull(long submissionId) {
        try {
            statusUpdater.failPending(submissionId, QUEUE_FULL_MESSAGE, Instant.now());
        } catch (RuntimeException e) {
            // 제출은 PENDING으로 남고, 서버가 다시 뜰 때 복구가 끝낸다.
            log.error("Could not end submission {} as SYSTEM_ERROR", submissionId, e);
        }
    }

    /**
     * 서버가 꺼질 때, 채점 중인 제출은 끝나기를 잠시 기다리고 대기열에서 기다리던 제출은 시작하지 않는다. 기다리던 제출은
     * PENDING으로 남고, 다음에 서버가 뜰 때 {@link InterruptedSubmissionRecovery}가 SYSTEM_ERROR로 끝낸다.
     *
     * <p>웹 서버는 이보다 먼저 멈추므로 그사이 새 제출은 들어오지 않는다. 이 빈은 DB를 쓰는 빈들에 기대므로 Spring이
     * DB 커넥션 풀보다 먼저 정리한다. 그래서 기다리는 동안 끝난 채점은 결과를 DB에 쓸 수 있다.
     *
     * <p>채점 중인 제출을 이렇게 기다려 주는 것은 JVM에만 신호가 갈 때({@code kill <pid>})다. Ctrl+C나 IntelliJ의
     * Stop으로 끄면 채점 컨테이너에 붙어 있는 docker CLI({@code docker start -a})도 같은 신호를 받는다.
     * {@code ./gradlew :api:bootRun}이면 Gradle이 api의 자식 프로세스에 SIGTERM을 보내고, 터미널의 {@code java -jar}면
     * 프로세스 그룹 전체가 SIGINT를 받고, IntelliJ의 Stop은 프로세스 트리 전체에 SIGINT를 보낸다. docker CLI는 그 신호를
     * 컨테이너로 넘기고 끝나므로, 그 제출은 기다릴 것 없이 바로 SYSTEM_ERROR "채점이 중단됐어요."로 끝난다(judge-core의
     * JudgeSession). 제출 코드의 잘못(RE 등)으로 남지 않는다.
     */
    @PreDestroy
    void shutdown() {
        List<Runnable> notStarted = new ArrayList<>();
        executor.getQueue().drainTo(notStarted);
        executor.shutdown();
        if (!notStarted.isEmpty()) {
            log.info("Shutting down; {} queued submission(s) stay PENDING until the next start", notStarted.size());
        }
        try {
            if (!executor.awaitTermination(SHUTDOWN_TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                log.warn("Judging did not finish within {}; interrupting the judge threads", SHUTDOWN_TIMEOUT);
                executor.shutdownNow();
                // 인터럽트된 채점은 컨테이너를 지우고 "채점이 중단됐어요." 결과를 쓴 뒤에 끝난다. 그 정리를 조금 더 기다린다.
                executor.awaitTermination(INTERRUPTED_CLEANUP_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
