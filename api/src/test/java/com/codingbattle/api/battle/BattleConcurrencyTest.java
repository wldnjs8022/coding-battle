package com.codingbattle.api.battle;

import static com.codingbattle.api.battle.BattleClient.TIMEOUT;
import static com.codingbattle.api.battle.BattleClient.idOf;
import static com.codingbattle.api.battle.BattleClient.map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codingbattle.api.BattleMessages;
import com.codingbattle.api.FakeWorker;
import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.TestClock;
import com.codingbattle.api.TransactionIsolationProbe;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.battle.BattleClient.Player;
import com.codingbattle.api.problem.Problem;
import com.codingbattle.api.problem.ProblemRepository;
import com.codingbattle.api.submission.JudgeResultService;
import com.codingbattle.api.submission.Submission;
import com.codingbattle.api.submission.SubmissionRepository;
import com.codingbattle.api.submission.SubmissionStatusUpdater;
import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserRepository;
import com.codingbattle.api.user.UserService;
import com.codingbattle.common.judge.JudgeResultMessage;
import com.codingbattle.common.judge.Verdict;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 같은 대결이나 같은 사람의 참여를 여러 곳이 동시에 바꾸려 할 때의 약속을 확인한다. 대결 행(방을 만들고 들어갈 때는 사용자
 * 행)을 먼저 잠가 줄을 세우고(READ COMMITTED), 끝내기는 조건부 UPDATE로 한 번만 한다. 소식은 커밋된 뒤에만 나간다.
 */
@IntegrationTest
class BattleConcurrencyTest {

    private static final String SLUG = "sum-two";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    UserService userService;

    @Autowired
    UserRepository userRepository;

    @Autowired
    JwtTokenService jwtTokenService;

    @Autowired
    TestClock clock;

    @Autowired
    BattleMessages messages;

    @Autowired
    BattleService battleService;

    @Autowired
    BattleReferee referee;

    @Autowired
    ProblemRepository problemRepository;

    @Autowired
    SubmissionRepository submissionRepository;

    @Autowired
    SubmissionStatusUpdater statusUpdater;

    @Autowired
    JudgeResultService judgeResultService;

    @Autowired
    TransactionIsolationProbe isolationProbe;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    PlatformTransactionManager transactionManager;

    private final ExecutorService executor = Executors.newCachedThreadPool();

    private BattleClient client;

    @BeforeEach
    void setUp() {
        client = new BattleClient(mockMvc, jsonMapper, userService, jwtTokenService, clock);
    }

    @AfterEach
    void stopThreads() throws InterruptedException {
        executor.shutdownNow();
        assertThat(executor.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void readyPressedByBothAtTheSameMomentStartsTheBattleOnce() throws Exception {
        for (int round = 0; round < 10; round++) {
            Player host = client.newPlayer("racer");
            Player guest = client.newPlayer("racer");
            Map<String, Object> created = client.createOk(host, SLUG);
            long battleId = idOf(created);
            client.joinOk(guest, (String) created.get("inviteCode"));

            // 두 스레드가 장벽에서 만나 같은 순간에 준비를 누른다.
            CyclicBarrier barrier = new CyclicBarrier(2);
            List<Future<BattleView>> readies = new ArrayList<>();
            for (Player player : List.of(host, guest)) {
                readies.add(executor.submit(() -> {
                    barrier.await();
                    return battleService.ready(player.id(), battleId);
                }));
            }
            for (Future<BattleView> ready : readies) {
                ready.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            }

            // 먼저 잠근 쪽은 상대가 아직 준비하지 않은 것을 보고, 뒤의 쪽은 앞 사람이 커밋한 준비를 보고 시작한다.
            assertThat(messages.toBattle(battleId, "PLAYER_READY")).hasSize(2);
            assertThat(messages.toBattle(battleId, "BATTLE_STARTED")).hasSize(1);
            assertThat(client.viewOk(host, battleId)).containsEntry("status", "IN_PROGRESS");
        }
    }

    /**
     * 한 사람이 같은 순간에 방 만들기를 두 번 눌러도 방은 하나만 생긴다. 두 요청이 모두 "참여 중인 대결이 없다"를 읽고 둘 다
     * 넣지 않도록, 사용자 행을 먼저 잠가 줄을 세운다(BattleRepository#lockUser). 뒤의 요청은 앞의 요청이 커밋한 방을 보고
     * ALREADY_IN_BATTLE로 끝난다.
     */
    @Test
    void creatingTwoRoomsAtTheSameMomentLeavesOne() throws Exception {
        for (int round = 0; round < 10; round++) {
            Player player = client.newPlayer("double");
            List<Object> outcomes = race(
                    () -> battleService.create(player.id(), SLUG),
                    () -> battleService.create(player.id(), SLUG));
            expectOneActiveBattle(player, outcomes);
        }
    }

    /** 방 만들기와 다른 방에 들어가기를 같은 순간에 해도, 끝나지 않은 대결에는 하나만 들어간다. */
    @Test
    void creatingAndJoiningAtTheSameMomentLeavesOne() throws Exception {
        for (int round = 0; round < 10; round++) {
            Player player = client.newPlayer("double");
            String othersCode = (String) client.createOk(client.newPlayer("other"), SLUG).get("inviteCode");
            List<Object> outcomes = race(
                    () -> battleService.create(player.id(), SLUG),
                    () -> battleService.join(player.id(), othersCode));
            expectOneActiveBattle(player, outcomes);
        }
    }

    /**
     * 종료 시각 정각에 온 기권. 스케줄러가 아직 상태를 바꾸지 않아 대결이 IN_PROGRESS로 남아 있어도, 제출과 힌트처럼
     * 거절한다(BATTLE_OVER). 결과는 종료 규칙대로 스케줄러가 정한다. 그러지 않으면 같은 기권이 스케줄러보다 먼저 잠금을
     * 얻으면 기권승이 되고, 늦으면 시간 종료가 된다.
     *
     * <p>스케줄러를 붙잡아 두려고, 먼저 시작한(id가 더 작은) 다른 대결의 행을 테스트가 잠가 둔다. 스케줄러는 진행 중인 대결을
     * id 순서로 하나씩 잠가 확인하므로 그 잠금 앞에서 기다리고, 그동안 이 대결에는 오지 못한다.
     */
    @Test
    void aForfeitAtTheEndTimeIsRefusedAndTheTimeRuleDecides() throws Exception {
        long blocker = client.startAndSkipCountdown(client.newPlayer("blocker"), client.newPlayer("blocker"), SLUG);
        Player host = client.newPlayer("host");
        Player guest = client.newPlayer("guest");
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        Instant endsAt = Instant.parse((String) client.viewOk(host, battleId).get("endsAt"));

        AtomicLong holderConnection = new AtomicLong();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> holder = executor.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            holderConnection.set(jdbcTemplate.queryForObject("SELECT CONNECTION_ID()", Long.class));
            jdbcTemplate.queryForObject("SELECT id FROM battles WHERE id = ? FOR UPDATE", Long.class, blocker);
            locked.countDown();
            awaitLatch(release);
        }));
        try {
            assertThat(locked.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
            awaitSchedulerWaitingForTheLockOf(blocker, holderConnection.get());

            // 종료 시각 정각. 스케줄러는 붙잡혀 있어서 이 대결은 아직 IN_PROGRESS다.
            clock.advanceTo(endsAt);
            assertThat(client.viewOk(host, battleId)).containsEntry("status", "IN_PROGRESS");
            client.forfeit(host, battleId)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("BATTLE_OVER"));
            // 거절된 기권은 아무것도 바꾸지 않았다.
            assertThat(client.viewOk(host, battleId)).containsEntry("status", "IN_PROGRESS");
            assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).isEmpty();
        } finally {
            release.countDown();
            holder.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        }

        // 스케줄러가 풀려나면 종료 규칙대로 끝낸다. 아무도 맞히지 못했으니 시간 종료, 무승부다.
        Map<String, Object> finished = client.awaitStatus(host, battleId, "FINISHED");
        assertThat(map(finished, "result")).containsEntry("finishReason", "TIME_UP").containsEntry("winnerUserId", null);
        await().atMost(TIMEOUT).until(() -> !messages.toBattle(battleId, "BATTLE_FINISHED").isEmpty());
        assertThat(messages.toBattle(battleId, "BATTLE_FINISHED")).singleElement()
                .satisfies(message -> assertThat(message).containsEntry("finishReason", "TIME_UP"));
    }

    @Test
    void finishersRacingForTheSameBattleFinishItExactlyOnce() throws Exception {
        for (int round = 0; round < 3; round++) {
            raceToFinishOneBattle();
        }
    }

    /**
     * 둘 다 맞힌 대결을 심판 여러 개(스케줄러가 부르는 확인)와 기권 요청이 동시에 끝내려 한다. 테스트가 대결 행을 먼저
     * 잠가 두어 모두 잠금 앞에 줄을 서게 한 뒤 한꺼번에 놓는다. 1초마다 도는 진짜 스케줄러도 끼어든다.
     */
    private void raceToFinishOneBattle() throws Exception {
        Player host = client.newPlayer("host");
        Player guest = client.newPlayer("guest");
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        Instant startsAt = Instant.parse((String) client.viewOk(host, battleId).get("startsAt"));

        // 두 사람의 정답 제출(10초, 12초)을 채점 중인 상태로 DB에 바로 넣는다. 아웃박스를 거치지 않아 FakeWorker는 모른다.
        long hostSubmission = insertBattleSubmission(host, battleId, startsAt.plusSeconds(10));
        long guestSubmission = insertBattleSubmission(guest, battleId, startsAt.plusSeconds(12));
        clock.advanceTo(startsAt.plusSeconds(20));

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> blocker = executor.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbcTemplate.queryForObject("SELECT id FROM battles WHERE id = ? FOR UPDATE", Long.class, battleId);
            locked.countDown();
            awaitLatch(release);
        }));
        assertThat(locked.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();

        // 잠금을 쥔 동안 둘 다 정답으로 바꾼다(이벤트 없이). 이제 누가 먼저 잠금을 얻든 끝낼 수 있다.
        for (long submissionId : List.of(hostSubmission, guestSubmission)) {
            assertThat(statusUpdater.finish(JudgeResultMessage.done(submissionId, Verdict.AC, null, 5, null), Instant.now()))
                    .isTrue();
        }
        CountDownLatch started = new CountDownLatch(7);
        List<Future<?>> referees = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            referees.add(executor.submit(() -> {
                started.countDown();
                referee.checkInNewTransaction(battleId);
            }));
        }
        Future<String> forfeit = executor.submit(() -> {
            started.countDown();
            try {
                battleService.forfeit(host.id(), battleId);
                return "finished";
            } catch (ApiException e) {
                return e.getErrorCode().name();
            }
        });
        assertThat(started.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        Thread.sleep(300); // 모두 잠금 앞에서 기다리게 한다
        release.countDown();
        blocker.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        for (Future<?> review : referees) {
            review.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        }
        String forfeitOutcome = forfeit.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);

        // 종료 소식은 한 번뿐이다(스케줄러가 끝냈다면 그 스레드에서 조금 늦게 나갈 수 있어 기다렸다가 더 오지 않는지 본다).
        await().atMost(TIMEOUT).until(() -> !messages.toBattle(battleId, "BATTLE_FINISHED").isEmpty());
        await().during(Duration.ofMillis(500)).atMost(TIMEOUT)
                .until(() -> messages.toBattle(battleId, "BATTLE_FINISHED").size() == 1);
        Map<String, Object> finishedMessage = messages.toBattle(battleId, "BATTLE_FINISHED").getFirst();
        Map<String, Object> result = map(client.viewOk(guest, battleId), "result");
        // 승자와 이유는 하나로 정해졌고, 소식과 DB가 같다.
        assertThat(result.get("winnerUserId")).isEqualTo(finishedMessage.get("winnerUserId"));
        assertThat(result.get("finishReason")).isEqualTo(finishedMessage.get("finishReason"));
        if (forfeitOutcome.equals("finished")) {
            // 기권이 먼저 잠금을 얻었다. 기권한 host가 지고 guest가 이긴다.
            assertThat(result).containsEntry("finishReason", "FORFEIT").containsEntry("winnerUserId", (int) guest.id());
        } else {
            // 심판이 먼저 둘 다 맞힌 것을 보고 끝냈다. 10초에 맞힌 host의 점수가 낮다. 기권은 이미 끝난 대결이라 거절됐다.
            assertThat(forfeitOutcome).isEqualTo(ErrorCode.BATTLE_OVER.name());
            assertThat(result).containsEntry("finishReason", "BOTH_SOLVED").containsEntry("winnerUserId", (int) host.id());
        }
    }

    @Test
    void aChangeThatIsRolledBackIsNeverAnnounced() throws Exception {
        Player host = client.newPlayer("host");
        Player guest = client.newPlayer("guest");
        Map<String, Object> created = client.createOk(host, SLUG);
        long battleId = idOf(created);
        client.joinOk(guest, (String) created.get("inviteCode"));
        client.readyOk(host, battleId);

        // 준비를 바깥 트랜잭션 안에서 누르고 그 트랜잭션을 롤백한다. 대결은 시작될 뻔했지만 DB에 남지 않았다.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertThat(battleService.ready(guest.id(), battleId).status()).isEqualTo(BattleStatus.IN_PROGRESS);
            status.setRollbackOnly();
        });

        assertThat(client.viewOk(host, battleId)).containsEntry("status", "WAITING");
        assertThat(messages.toBattle(battleId, "PLAYER_READY")).hasSize(1);
        assertThat(messages.toBattle(battleId, "BATTLE_STARTED")).isEmpty();
    }

    @Test
    void judgeResultsAreAppliedUnderReadCommitted() {
        // 대결의 점수 계산이 결과를 쓴 트랜잭션 안에서 돈다. 그 트랜잭션이 정말 READ COMMITTED인지 커넥션에 물어본다.
        User user = userService.findOrCreate("isolation_probe");
        Problem problem = problemRepository.findBySlug(SLUG).orElseThrow();
        long applied = submissionRepository.save(
                new Submission(user, problem, FakeWorker.uniqueCode("isolation-apply"), Instant.now())).getId();
        long gaveUp = submissionRepository.save(
                new Submission(user, problem, FakeWorker.uniqueCode("isolation-give-up"), Instant.now())).getId();

        judgeResultService.apply(JudgeResultMessage.done(applied, Verdict.AC, null, 3, null));
        judgeResultService.giveUp(gaveUp);

        assertThat(isolationProbe.isolationWhenJudged(applied)).isEqualTo("READ-COMMITTED");
        assertThat(isolationProbe.isolationWhenJudged(gaveUp)).isEqualTo("READ-COMMITTED");
        // 따로 정하지 않은 트랜잭션은 MySQL의 기본값이다. 위의 값이 저절로 나온 것이 아님을 보인다.
        String defaultIsolation = new TransactionTemplate(transactionManager).execute(
                status -> jdbcTemplate.queryForObject("SELECT @@transaction_isolation", String.class));
        assertThat(defaultIsolation).isEqualTo("REPEATABLE-READ");
    }

    /**
     * 두 일을 두 스레드에서 같은 순간에 시작한다(장벽에서 만나 함께 출발). 일마다 돌려준 대결 화면이나 던진 ApiException을
     * 돌려준다.
     */
    private List<Object> race(Callable<BattleView> first, Callable<BattleView> second) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        List<Future<Object>> futures = new ArrayList<>();
        for (Callable<BattleView> task : List.of(first, second)) {
            futures.add(executor.submit(() -> {
                barrier.await();
                try {
                    return task.call();
                } catch (ApiException e) {
                    return e;
                }
            }));
        }
        List<Object> outcomes = new ArrayList<>();
        for (Future<Object> future : futures) {
            outcomes.add(future.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS));
        }
        return outcomes;
    }

    /** 하나는 대결에 들어갔고 다른 하나는 그 대결을 알려 주며 거절됐다. DB에도 끝나지 않은 대결이 하나뿐이다. */
    private void expectOneActiveBattle(Player player, List<Object> outcomes) {
        List<BattleView> entered = outcomes.stream().filter(BattleView.class::isInstance).map(BattleView.class::cast).toList();
        assertThat(entered).as("entered battles of %s", outcomes).hasSize(1);
        assertThat(outcomes).filteredOn(ApiException.class::isInstance).singleElement()
                .isInstanceOfSatisfying(ApiException.class, refusal -> {
                    assertThat(refusal.getErrorCode()).isEqualTo(ErrorCode.ALREADY_IN_BATTLE);
                    assertThat(refusal.getProperties()).containsEntry("battleId", entered.getFirst().id());
                });
        Long active = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM battle_participants p
                JOIN battles b ON b.id = p.battle_id
                WHERE p.user_id = ? AND b.status IN ('WAITING', 'IN_PROGRESS', 'FINISHING')""", Long.class, player.id());
        assertThat(active).isEqualTo(1);
    }

    /**
     * 1초마다 도는 스케줄러가 battleId의 행 잠금을 기다리기 시작할 때까지 기다린다. 같은 DB 계정의 연결은 SHOW PROCESSLIST로
     * 볼 수 있어서, 테스트가 잠금을 쥔 연결(holderConnection) 말고 그 행을 잠그려는 문장이 실행 중인지 본다. 이 테스트에서 그
     * 대결을 잠그려는 것은 스케줄러뿐이다.
     */
    private void awaitSchedulerWaitingForTheLockOf(long battleId, long holderConnection) {
        String lockStatement = "FROM battles WHERE id = " + battleId + " FOR UPDATE";
        await().atMost(TIMEOUT).until(() -> jdbcTemplate.queryForList("SHOW FULL PROCESSLIST").stream()
                .anyMatch(row -> ((Number) row.get("Id")).longValue() != holderConnection
                        && row.get("Info") instanceof String statement && statement.contains(lockStatement)));
    }

    /** 채점 중인 대결 제출을 아웃박스 없이 DB에 바로 넣는다. */
    private long insertBattleSubmission(Player player, long battleId, Instant submittedAt) {
        User user = userRepository.findById(player.id()).orElseThrow();
        Problem problem = problemRepository.findBySlug(SLUG).orElseThrow();
        Submission submission = new Submission(
                user, problem, FakeWorker.uniqueCode("race"), submittedAt, battleId);
        return submissionRepository.save(submission).getId();
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                throw new IllegalStateException("The test did not release the lock");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
