package com.codingbattle.api.submission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.codingbattle.api.FakeJudge;
import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.problem.Problem;
import com.codingbattle.api.problem.ProblemRepository;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserService;
import com.codingbattle.judge.JudgeResult;
import com.codingbattle.judge.Verdict;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 채점 흐름의 안쪽을 확인한다. 커밋한 뒤에야 채점 스레드에 넘기는지, 조건부 UPDATE가 끝난 제출을 덮어쓰지 않는지,
 * 같은 제출을 두 곳에서 다뤄도 한 번만 채점하고 먼저 끝낸 결과가 남는지, 서버가 다시 뜰 때 이전 서버가 남긴 제출만 정리하는지.
 */
@IntegrationTest
class SubmissionJudgingTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    /** 채점 스레드에 넘어갔다면 그 안에 채점됐을 시간. 넘어가지 않았음을 확인할 때 이만큼 지켜본다. */
    private static final Duration QUIET_PERIOD = Duration.ofMillis(500);

    @Autowired
    SubmissionService submissionService;

    @Autowired
    SubmissionJudger submissionJudger;

    @Autowired
    SubmissionRepository submissionRepository;

    @Autowired
    SubmissionStatusUpdater statusUpdater;

    @Autowired
    InterruptedSubmissionRecovery recovery;

    @Autowired
    ApplicationEventPublisher eventPublisher;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    UserService userService;

    @Autowired
    ProblemRepository problemRepository;

    @Autowired
    FakeJudge fakeJudge;

    private User user;
    private Problem problem;
    private TransactionTemplate transaction;

    @BeforeEach
    void setUp() {
        user = userService.findOrCreate("judging_tester");
        problem = problemRepository.findBySlug("sum-two").orElseThrow();
        transaction = new TransactionTemplate(transactionManager);
    }

    @Test
    void submissionRolledBackWithItsTransactionIsNeverJudged() {
        String code = FakeJudge.uniqueCode("rolled-back");

        transaction.executeWithoutResult(status -> {
            submissionService.submit(user.getId(), new SubmitRequest("sum-two", code));
            status.setRollbackOnly();
        });

        await().during(QUIET_PERIOD).atMost(QUIET_PERIOD.plusSeconds(1)).until(() -> !fakeJudge.hasJudged(code));
        Integer rows = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submissions WHERE code = ?", Integer.class, code);
        assertThat(rows).isZero();
    }

    @Test
    void handOffToTheJudgeThreadWaitsForTheCommit() {
        // 이미 커밋된 PENDING 제출에 대해, 롤백할 트랜잭션 안에서 "새 제출" 이벤트를 낸다. 커밋을 기다리지 않고 채점
        // 스레드에 넘기는 구현이라면 이 제출은 DB에 이미 있으므로 채점되고 만다.
        String code = FakeJudge.uniqueCode("after-commit");
        long id = insert(code, Instant.now());

        transaction.executeWithoutResult(status -> {
            eventPublisher.publishEvent(new SubmissionCreatedEvent(id));
            status.setRollbackOnly();
        });

        await().during(QUIET_PERIOD).atMost(QUIET_PERIOD.plusSeconds(1)).until(() -> !fakeJudge.hasJudged(code));
        assertThat(find(id).getStatus()).isEqualTo(SubmissionStatus.PENDING);

        // 같은 이벤트도 트랜잭션이 커밋되면 채점 스레드에 넘어간다.
        transaction.executeWithoutResult(status -> eventPublisher.publishEvent(new SubmissionCreatedEvent(id)));

        await().atMost(TIMEOUT).until(() -> find(id).getStatus() == SubmissionStatus.DONE);
        assertThat(fakeJudge.hasJudged(code)).isTrue();
    }

    @Test
    void conditionalUpdatesNeverOverwriteAFinishedSubmission() {
        long id = insert(FakeJudge.uniqueCode("conditional"), Instant.now());
        JudgeResult first = new JudgeResult(Verdict.WA, "02", 15, "처음 결과");
        Instant firstJudgedAt = Instant.parse("2026-12-01T03:00:00Z");

        assertThat(statusUpdater.startJudging(id)).isTrue();
        assertThat(statusUpdater.startJudging(id)).isFalse();
        assertThat(statusUpdater.finishJudging(id, first, firstJudgedAt)).isTrue();
        // 같은 제출의 결과가 한 번 더 와도(2단계에서 큐가 두 번 배달해도) 처음 결과가 남는다.
        assertThat(statusUpdater.finishJudging(id, new JudgeResult(Verdict.AC, null, 3, null), Instant.now())).isFalse();
        assertThat(statusUpdater.failPending(id, "늦게 온 실패", Instant.now())).isFalse();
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
    void theSameSubmissionHandedToTheJudgeTwiceIsJudgedOnce() throws Exception {
        // 같은 제출이 채점에 두 번 넘어올 수 있다(2단계에서는 큐가 같은 메시지를 두 번 배달할 수 있다). PENDING → JUDGING
        // 조건부 UPDATE에 먼저 성공한 쪽만 채점하고, 늦게 온 쪽은 0행을 받아 채점하지 않고 돌아간다.
        String code = FakeJudge.uniqueCode("handed-twice");
        CountDownLatch release = new CountDownLatch(1);
        fakeJudge.willWaitThenReturn(code, release, FakeJudge.ACCEPTED);
        long id = insert(code, Instant.now());
        Thread first = Thread.ofPlatform().start(() -> submissionJudger.judge(id));
        try {
            await().atMost(TIMEOUT).until(() -> fakeJudge.timesJudged(code) == 1);

            submissionJudger.judge(id);

            assertThat(fakeJudge.timesJudged(code)).isEqualTo(1);
        } finally {
            release.countDown();
            first.join(TIMEOUT.toMillis());
        }
        assertThat(find(id).getVerdict()).isEqualTo(Verdict.AC);
    }

    @Test
    void resultArrivingAfterStartupRecoveryEndedTheSubmissionIsDropped() throws Exception {
        // 서버 두 대가 같은 DB를 쓸 때 한 대가 다시 뜨면, 다른 서버가 채점 중인 제출을 복구가 먼저 끝낼 수 있다.
        // 그 뒤에 도착한 채점 결과는 "JUDGING일 때만" 쓰는 조건부 UPDATE에 막혀 버려지고, 먼저 끝낸 결과가 남는다.
        String code = FakeJudge.uniqueCode("judged-after-recovery");
        CountDownLatch release = new CountDownLatch(1);
        fakeJudge.willWaitThenReturn(code, release, FakeJudge.ACCEPTED);
        long id = insert(code, Instant.now().minus(Duration.ofDays(1)));
        Thread judging = Thread.ofPlatform().start(() -> submissionJudger.judge(id));
        try {
            await().atMost(TIMEOUT).until(() -> fakeJudge.timesJudged(code) == 1);

            recovery.recover();
        } finally {
            release.countDown();
            judging.join(TIMEOUT.toMillis());
        }

        Submission submission = find(id);
        assertThat(submission.getVerdict()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(submission.getMessage()).isEqualTo(InterruptedSubmissionRecovery.RESTARTED_MESSAGE);
    }

    @Test
    void startupRecoveryEndsOnlySubmissionsLeftByThePreviousServer() {
        // 다른 테스트가 남긴 오래된 미완료 제출이 있다면 먼저 정리해서, 아래에서 세는 개수가 이 테스트의 것만 되게 한다.
        recovery.recover();
        Instant beforeThisServer = Instant.now().minus(Duration.ofDays(1));
        long pending = insert(FakeJudge.uniqueCode("left-pending"), beforeThisServer);
        long judging = insert(FakeJudge.uniqueCode("left-judging"), beforeThisServer);
        statusUpdater.startJudging(judging);
        long done = insert(FakeJudge.uniqueCode("left-done"), beforeThisServer);
        statusUpdater.startJudging(done);
        statusUpdater.finishJudging(done, FakeJudge.ACCEPTED, beforeThisServer.plusSeconds(5));
        // 이 서버가 뜬 뒤에 들어온 제출은 이 서버가 채점할 것이므로 건드리지 않는다.
        long fresh = insert(FakeJudge.uniqueCode("fresh"), Instant.now());

        int recovered = recovery.recover();

        assertThat(recovered).isEqualTo(2);
        for (long id : List.of(pending, judging)) {
            Submission submission = find(id);
            assertThat(submission.getStatus()).isEqualTo(SubmissionStatus.DONE);
            assertThat(submission.getVerdict()).isEqualTo(Verdict.SYSTEM_ERROR);
            assertThat(submission.getMessage()).isEqualTo("서버가 다시 시작돼 채점이 중단됐어요. 다시 제출해 주세요.");
            assertThat(submission.getFailedCase()).isNull();
            assertThat(submission.getTimeMs()).isNull();
            assertThat(submission.getJudgedAt()).isNotNull();
        }
        assertThat(find(done).getVerdict()).isEqualTo(Verdict.AC);
        assertThat(find(fresh).getStatus()).isEqualTo(SubmissionStatus.PENDING);
    }

    /** 채점 대기열을 거치지 않고 PENDING 제출을 DB에 바로 넣는다. */
    private long insert(String code, Instant submittedAt) {
        return submissionRepository.save(new Submission(user, problem, code, submittedAt)).getId();
    }

    private Submission find(long id) {
        return submissionRepository.findById(id).orElseThrow();
    }
}
