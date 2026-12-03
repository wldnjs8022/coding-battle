package com.codingbattle.api.battle;

import static com.codingbattle.api.battle.BattleClient.list;
import static com.codingbattle.api.battle.BattleClient.longOf;
import static org.awaitility.Awaitility.await;

import com.codingbattle.api.BattleMessages;
import com.codingbattle.api.FakeWorker;
import com.codingbattle.api.TestClock;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.battle.BattleClient.Player;
import com.codingbattle.api.battle.SerialOracle.Forfeit;
import com.codingbattle.api.battle.SerialOracle.Judge;
import com.codingbattle.api.battle.SerialOracle.Op;
import com.codingbattle.api.battle.SerialOracle.Outcome;
import com.codingbattle.api.battle.SerialOracle.Standing;
import com.codingbattle.api.battle.SerialOracle.SubmissionState;
import com.codingbattle.api.battle.SerialOracle.Submit;
import com.codingbattle.api.problem.Problem;
import com.codingbattle.api.problem.ProblemRepository;
import com.codingbattle.api.submission.JudgeResultService;
import com.codingbattle.api.submission.Submission;
import com.codingbattle.api.submission.SubmissionRepository;
import com.codingbattle.api.submission.SubmissionService;
import com.codingbattle.api.submission.SubmissionStatus;
import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserRepository;
import com.codingbattle.api.user.UserService;
import com.codingbattle.common.judge.JudgeResultMessage;
import com.codingbattle.common.judge.Verdict;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * 같은 대결을 여러 곳이 한꺼번에 끝내려는 판을 차리고, 요청을 장벽 하나로 한꺼번에 놓고, 끝 상태를 살피는 도구. 4단계의 완성
 * 조건(BattleFinishRaceTest)과 동시성 실험(ConcurrencyLab)이 같은 판을 돌리도록 함께 쓴다. 완성 조건은 살핀 것
 * ({@link Observation})에 틀린 것이 없다고 단언하고, 실험은 판을 여러 번 돌려 틀린 판을 세고 시간과 잠금을 잰다.
 *
 * <p>상황({@link Scenario})은 여섯이다.
 * <ul>
 *   <li>S1 동시 정답: 두 사람의 정답 결과가 같은 때 반영된다. 같은 결과의 중복 배달과 스케줄러의 확인이 섞인다.</li>
 *   <li>S2 정답과 시간 종료 겹침: 종료 시각에 한 사람의 시간 안 정답 결과가 확인들, 상대의 기권(모두 거절돼야 한다)과 겹친다.</li>
 *   <li>S3 FINISHING 처리: 시간이 끝나 결과를 기다리는 대결에 남은 결과들이 확인들과 같은 때 온다.</li>
 *   <li>S4 혼합: 종료 시각 전에 두 사람의 기권, 정답 결과, 확인이 한꺼번에 온다.</li>
 *   <li>S5 마감 직전 제출: 종료 시각 1ms 전에 받은 제출의 트랜잭션이 종료 시각이 지난 뒤에 커밋되고, 그사이 확인들이
 *       끝내려 한다.</li>
 *   <li>S6 결과 둘이 겹침: 확인도 기권도 없이 채점 결과 둘만 한꺼번에 온다. 끝내려면 두 결과가 다 있어야 하는 판이라, 두 결과가
 *       서로를 채점 중으로 본 채 커밋하면 끝낼 때를 놓친다.</li>
 * </ul>
 *
 * <p>판마다 요청 100개를 장벽 하나로 한꺼번에 놓는다(S5는 열어 둔 제출 하나와 확인 99개, S6은 채점 결과 둘). 요청은 진짜
 * 경로로 보낸다. 채점 결과는 JudgeResultService(apply, DLQ로 간 채점 요청이면 giveUp), 확인은 스케줄러가 대결마다 부르는
 * BattleReferee#checkInNewTransaction, 기권은 BattleService다. 1초마다 도는 진짜 스케줄러는 멈춰 두고(BattleTicker#pause), 판이
 * 끝나면 확인을 한 번 더 한다. 1초 뒤에 스케줄러가 할 일을 대신하는 것이다. DB 연결 풀은 설정 그대로(HikariCP 기본 10개)이고,
 * 시계(TestClock)는 판 동안 멈춰 있다.
 *
 * <p>누가 끝냈는지({@link FinishedBy})도 본다. 판의 요청은 종류의 이름을 붙인 스레드에서, 판 뒤의 확인은 따로 이름을 붙인
 * 스레드에서 돈다. 종료 소식은 끝낸 트랜잭션이 커밋된 뒤 그 스레드에서 나가므로, 소식을 보낸 스레드(BattleMessages)가 끝낸
 * 쪽이다. 시계가 판 동안 멈춰 있으니 끝낼 때는 결과나 기권이 만든다. 확인이 끝냈다면 그 결과가 끝낼 때를 놓친 것이다. 다만
 * S5의 첫 단계에서 순진한 방법의 확인이 끝낸 판은 늦은 종료가 아니라 시간 안의 제출을 무시한 이른 종료다.
 *
 * <p>경우는 판 번호를 3으로 나눈 나머지로 고른다({@link Scenario#caseOf}). S1~S3과 S6은 경우가 셋이라(예: S1은 점수가 낮은
 * 쪽, 점수가 같으면 먼저 맞힌 쪽, 무승부) 판 수가 3의 배수면 경우마다 같은 수만큼 돈다. S4와 S5는 경우가 둘이다. 나머지가
 * 1이면 두 번째 경우이고 0과 2는 같은 첫 경우라서, 첫 경우가 두 배로 돈다.
 *
 * <p>Spring 컨텍스트에서 빈을 꺼내 쓰기만 하고 빈을 더하지 않는다. 그래서 다른 통합 테스트와 같은 컨텍스트(와 Testcontainers의
 * MySQL, RabbitMQ)를 그대로 쓴다. 테스트마다 만들고, 끝나면 닫는다({@link #close}).
 */
final class FinishRace implements AutoCloseable {

    static final String SLUG = "sum-two";
    static final int REQUESTS = 100;
    /** 한 판의 요청이 모두 끝나기를 기다리는 상한. 줄을 선 트랜잭션 100개가 연결 10개를 나눠 써도 넉넉하다. */
    static final Duration ROUND_TIMEOUT = Duration.ofSeconds(60);

    static final String TICKED = "ticked";
    static final String JUDGED = "judged";
    static final String FORFEITED_BY = "forfeited by ";
    static final String REFUSED = "refused ";
    /** 예외로 끝난 요청의 응답 앞부분. 뒤에 예외의 종류와 메시지가 붙는다. */
    static final String FAILED = "failed ";

    /** 판의 요청이 도는 스레드의 이름 앞부분. 뒤에 요청의 종류가 붙는다(예: race-JUDGE). */
    static final String THREAD_PREFIX = "race-";
    /** 판 뒤의 확인(1초 뒤의 스케줄러)이 도는 스레드의 이름. */
    static final String AFTER_RACE_CHECK_THREAD = "race-after-check";

    private static final Logger log = LoggerFactory.getLogger(FinishRace.class);

    /** Hikari가 연결을 빌려줄 때마다 걸린 시간을 재는 타이머(Micrometer). 연결 풀에서 기다린 시간을 여기서 읽는다. */
    private static final String POOL_ACQUIRE_TIMER = "hikaricp.connections.acquire";

    private final BattleClient client;
    private final TestClock clock;
    private final BattleMessages messages;
    private final BattleService battleService;
    private final BattleReferee referee;
    private final BattleRepository repository;
    private final BattleFinishers finishers;
    private final BattleTicker ticker;
    private final BattleProperties properties;
    private final BattleClock battleClock;
    private final FinishStats stats;
    private final UserRepository userRepository;
    private final ProblemRepository problemRepository;
    private final SubmissionRepository submissionRepository;
    private final SubmissionService submissionService;
    private final JudgeResultService judgeResultService;
    private final FakeWorker fakeWorker;
    private final JdbcTemplate jdbcTemplate;
    private final PlatformTransactionManager transactionManager;
    private final NaiveFinishers.NaiveConditionalFinisher naiveConditional;
    private final NaiveFinishers.NaiveResultFinisher naiveResult;
    private final @Nullable Timer poolAcquire;

    /**
     * 연결 풀 밖의 DB 연결 하나. 어느 트랜잭션이 대결 행을 기다리는지 InnoDB의 잠금 기다림으로 들여다보고
     * ({@link #isWaitingForTheBattleRow}), 판 앞뒤의 InnoDB 잠금 수를 읽는다. 판의 트랜잭션들이 풀의 연결 10개를 모두 쥐고
     * 기다리는 동안에도 들여다볼 수 있어야 해서 풀에서 빌리지 않는다. 데드락 수(information_schema.INNODB_METRICS)는 PROCESS
     * 권한이 있어야 읽혀서 root로 붙는다. 테스트가 쓰고 버리는 Testcontainers의 MySQL이고, root의 비밀번호는 앱 계정과 같다
     * (Testcontainers가 MYSQL_ROOT_PASSWORD를 같은 값으로 정한다).
     */
    private final SingleConnectionDataSource observerConnection;
    private final JdbcTemplate observer;

    private final ExecutorService executor = Executors.newFixedThreadPool(REQUESTS + 10);

    /** 붙잡아 둔 채점과 트랜잭션. 테스트가 중간에 실패해도 {@link #close}가 모두 풀어 준다. */
    private final List<CountDownLatch> holds = new CopyOnWriteArrayList<>();

    private Variant variant;

    FinishRace(ApplicationContext context) {
        this.clock = context.getBean(TestClock.class);
        this.client = new BattleClient(context.getBean(MockMvc.class), context.getBean(JsonMapper.class),
                context.getBean(UserService.class), context.getBean(JwtTokenService.class), clock);
        this.messages = context.getBean(BattleMessages.class);
        this.battleService = context.getBean(BattleService.class);
        this.referee = context.getBean(BattleReferee.class);
        this.repository = context.getBean(BattleRepository.class);
        this.finishers = context.getBean(BattleFinishers.class);
        this.ticker = context.getBean(BattleTicker.class);
        this.properties = context.getBean(BattleProperties.class);
        this.battleClock = context.getBean(BattleClock.class);
        this.stats = context.getBean(FinishStats.class);
        this.userRepository = context.getBean(UserRepository.class);
        this.problemRepository = context.getBean(ProblemRepository.class);
        this.submissionRepository = context.getBean(SubmissionRepository.class);
        this.submissionService = context.getBean(SubmissionService.class);
        this.judgeResultService = context.getBean(JudgeResultService.class);
        this.fakeWorker = context.getBean(FakeWorker.class);
        this.jdbcTemplate = context.getBean(JdbcTemplate.class);
        this.transactionManager = context.getBean(PlatformTransactionManager.class);
        this.naiveConditional = new NaiveFinishers.NaiveConditionalFinisher(
                repository, context.getBean(BattleNotifier.class), battleClock, properties, stats);
        this.naiveResult = new NaiveFinishers.NaiveResultFinisher(
                repository, context.getBean(BattleNotifier.class), battleClock, properties, stats);
        MeterRegistry meterRegistry = context.getBeanProvider(MeterRegistry.class).getIfAvailable();
        this.poolAcquire = meterRegistry == null ? null : meterRegistry.find(POOL_ACQUIRE_TIMER).timer();
        MySQLContainer mysql = context.getBean(MySQLContainer.class);
        this.observerConnection = new SingleConnectionDataSource(mysql.getJdbcUrl(), "root", mysql.getPassword(), true);
        this.observer = new JdbcTemplate(observerConnection);
        this.variant = Variant.valueOf(finishers.configured().name());
        ticker.pause();
    }

    /** 붙잡아 둔 것을 모두 풀고, 끝내기 방법과 스케줄러를 처음대로 돌려놓는다. */
    @Override
    public void close() throws InterruptedException {
        holds.forEach(CountDownLatch::countDown);
        finishers.useConfigured();
        ticker.resume();
        executor.shutdownNow();
        boolean stopped = executor.awaitTermination(30, TimeUnit.SECONDS);
        observerConnection.destroy();
        if (!stopped) {
            throw new IllegalStateException("The race threads did not stop within 30 s");
        }
    }

    // ---- 방법과 상황 ----

    /** 같은 대결을 한꺼번에 끝내려는 상황. */
    enum Scenario {
        S1_BOTH_SOLVE_AT_ONCE,
        S2_SOLVE_AT_TIME_UP,
        S3_FINISHING,
        S4_MIXED,
        S5_SUBMIT_AT_THE_LAST_MOMENT,
        S6_TWO_RESULTS_AT_ONCE;

        /** 판 하나에 장벽으로 놓는 요청 수. S5는 열어 둔 제출 하나와 이만큼의 확인이다. */
        int requests() {
            return switch (this) {
                case S5_SUBMIT_AT_THE_LAST_MOMENT -> REQUESTS - 1;
                case S6_TWO_RESULTS_AT_ONCE -> 2;
                default -> REQUESTS;
            };
        }

        /** 경우의 수. S4와 S5는 둘, 나머지는 셋이다. */
        int cases() {
            return this == S4_MIXED || this == S5_SUBMIT_AT_THE_LAST_MOMENT ? 2 : 3;
        }

        /**
         * round판이 쓰는 경우(0부터). 경우가 셋이면 판 번호를 3으로 나눈 나머지다. 둘이면 나머지가 1일 때만 두 번째 경우(1)이고
         * 0과 2는 첫 경우(0)라서, 첫 경우가 두 배로 돈다.
         */
        int caseOf(int round) {
            int remainder = round % 3;
            return cases() == 3 ? remainder : remainder == 1 ? 1 : 0;
        }
    }

    /** 끝내기 방법. 위의 셋은 운영 코드의 방법이고, 아래 셋은 테스트에만 있는 순진한 방법이다({@link NaiveFinishers}). */
    enum Variant {
        PESSIMISTIC,
        CONDITIONAL,
        OPTIMISTIC,
        /** 확인 단계가 없는 조건부 UPDATE({@link NaiveFinishers.NaiveConditionalFinisher}). */
        NAIVE_CONDITIONAL,
        /**
         * 진짜 낙관적 락인데 제출이 version을 올리지 않는다({@link NaiveFinishers#submitWithoutVersionBump}). 판 안에 제출이 없는
         * S1~S4와 S6에서는 OPTIMISTIC과 같다.
         */
        NAIVE_OPTIMISTIC,
        /**
         * 진짜 조건부 UPDATE인데 채점 결과도 확인처럼 바꿀 것이 없어 보이면 행을 잡지 않는다
         * ({@link NaiveFinishers.NaiveResultFinisher}). 결과가 "바꿀 것이 없다"고 볼 때만 CONDITIONAL과 다르게 돈다.
         */
        NAIVE_RESULT;

        static Variant of(FinishStrategy strategy) {
            return valueOf(strategy.name());
        }

        boolean naive() {
            return this == NAIVE_CONDITIONAL || this == NAIVE_OPTIMISTIC || this == NAIVE_RESULT;
        }

        /** 대결 제출이 버전 규칙대로 version을 올리는지. */
        boolean submitBumpsVersion() {
            return this != NAIVE_OPTIMISTIC;
        }
    }

    /** 이제부터 variant로 끝낸다. S5의 제출도 variant대로 한다(NAIVE_OPTIMISTIC이면 version을 올리지 않는다). */
    void use(Variant variant) {
        switch (variant) {
            case PESSIMISTIC -> finishers.use(FinishStrategy.PESSIMISTIC);
            case CONDITIONAL -> finishers.use(FinishStrategy.CONDITIONAL);
            case OPTIMISTIC, NAIVE_OPTIMISTIC -> finishers.use(FinishStrategy.OPTIMISTIC);
            case NAIVE_CONDITIONAL -> finishers.use(naiveConditional);
            case NAIVE_RESULT -> finishers.use(naiveResult);
        }
        this.variant = variant;
    }

    Variant variant() {
        return variant;
    }

    // ---- 판 차리기 (S1~S4) ----

    /** 판 하나의 대결. 둘 다 준비했고 시계는 시작 시각에 있다. */
    record Round(Player host, Player guest, long battleId, Instant startsAt, Instant endsAt) {
    }

    /**
     * 판이 끝났을 때 바라는 모습. 맞는지는 정답지(SerialOracle)가 가리고, 이것은 상황을 차린 쪽이 바란 끝을 한 번 더 적어 둔
     * 것이다. 둘이 어긋나면 상황을 잘못 차린 것이다.
     *
     * @param reason       끝난 이유. null이면 이유는 정하지 않는다(정답지의 끝 중 무엇이든 된다)
     * @param winnerUserId reason이 있을 때 이긴 사람. 무승부면 null
     */
    record Expected(BattleStatus status, @Nullable FinishReason reason, @Nullable Long winnerUserId) {

        static Expected finished(FinishReason reason, @Nullable Long winnerUserId) {
            return new Expected(BattleStatus.FINISHED, reason, winnerUserId);
        }

        static Expected finishedSomehow() {
            return new Expected(BattleStatus.FINISHED, null, null);
        }

        static Expected waitingForTheResult() {
            return new Expected(BattleStatus.FINISHING, null, null);
        }

        boolean matches(Outcome outcome) {
            return outcome.status() == status
                    && (reason == null || (outcome.reason() == reason && Objects.equals(outcome.winnerUserId(), winnerUserId)));
        }
    }

    /** 요청의 종류. 실험이 종류마다 걸린 시간을 따로 본다. 판의 요청은 이 이름을 붙인 스레드에서 돈다({@link #threadName}). */
    enum Kind {
        /** 1초마다 도는 스케줄러가 대결 하나에 하는 확인. */
        CHECK,
        /** 채점 결과(DONE)의 반영. 워커가 보낸 결과이거나, DLQ로 간 채점 요청을 SYSTEM_ERROR로 끝낸 것이다. */
        JUDGE,
        /** 기권 요청. */
        FORFEIT;

        String threadName() {
            return THREAD_PREFIX + name();
        }
    }

    /**
     * 대결을 끝낸(종료 소식을 보낸) 쪽. 종료 소식은 끝낸 트랜잭션이 커밋된 뒤 그 스레드에서 나가고(BattleNotifier),
     * BattleMessages가 소식마다 보낸 스레드의 이름을 남긴다. 그 이름으로 가린다.
     */
    enum FinishedBy {
        /** 채점 결과를 반영한 트랜잭션. */
        RESULT,
        /** 기권 요청. */
        FORFEIT,
        /** 판 안의 확인. 1초마다 도는 스케줄러의 확인을 대신한 요청이다. */
        CHECK_IN_RACE,
        /** 판 뒤의 확인. 1초 뒤의 스케줄러를 대신한다. */
        CHECK_AFTER_RACE,
        /** 끝나지 않았다. */
        NONE,
        /** 판의 것이 아닌 스레드가 보냈다. 나오면 안 된다. */
        OTHER;

        /**
         * 확인이 끝냈는지(판 안이든 뒤든). 시계가 판 동안 멈춰 있으니 끝낼 때는 결과나 기권이 만들고, 확인이 끝냈다면 그 결과가
         * 끝낼 때를 놓친 것이다. S5의 첫 단계에서 순진한 방법의 확인이 끝낸 것은 예외로, 시간 안의 제출을 무시한 이른 종료다.
         */
        boolean byCheck() {
            return this == CHECK_IN_RACE || this == CHECK_AFTER_RACE;
        }

        /** 종료 소식을 보낸 스레드들(보낸 순서)로 가린다. 소식이 둘 이상이면(그 자체로 틀린 판이다) 첫 소식을 본다. */
        static FinishedBy of(List<String> senders) {
            if (senders.isEmpty()) {
                return NONE;
            }
            String sender = senders.getFirst();
            if (sender.equals(AFTER_RACE_CHECK_THREAD)) {
                return CHECK_AFTER_RACE;
            }
            if (sender.equals(Kind.CHECK.threadName())) {
                return CHECK_IN_RACE;
            }
            if (sender.equals(Kind.JUDGE.threadName())) {
                return RESULT;
            }
            if (sender.equals(Kind.FORFEIT.threadName())) {
                return FORFEIT;
            }
            log.warn("A BATTLE_FINISHED of the race was sent from an unexpected thread {}", sender);
            return OTHER;
        }
    }

    /** 장벽 앞에 세울 요청 하나. */
    record Request(Kind kind, Callable<String> action) {
    }

    /**
     * 장벽 앞에 세운 판 하나. 대결은 이미 차려 두었다.
     *
     * @param now      확인, 채점 결과, 기권이 보는 시각. 판 동안 시계는 멈춰 있다
     * @param requests 한꺼번에 놓을 요청들
     * @param ops      정답지에 넣을 일
     */
    record Prepared(Scenario scenario, Round round, Instant now, List<Request> requests, List<Op> ops, Expected expected) {
    }

    /** S1~S4와 S6의 판 하나를 차린다. round는 판 번호이고, 상황의 경우를 고른다({@link Scenario#caseOf}). */
    Prepared prepare(Scenario scenario, int round) throws Exception {
        return switch (scenario) {
            case S1_BOTH_SOLVE_AT_ONCE -> bothSolveAtOnce(round);
            case S2_SOLVE_AT_TIME_UP -> solveAtTimeUp(round);
            case S3_FINISHING -> resultsArriveWhileFinishing(round);
            case S4_MIXED -> forfeitsResultsAndChecksAtOnce(round);
            case S5_SUBMIT_AT_THE_LAST_MOMENT ->
                    throw new IllegalArgumentException("S5 holds a submission open; use raceAtTheLastMoment");
            case S6_TWO_RESULTS_AT_ONCE -> twoResultsAtOnce(round);
        };
    }

    /**
     * S1. 두 사람 모두 정답을 채점 중으로 둔 채, 두 결과(같은 결과의 중복 배달 넷씩 더)와 확인 90개를 한꺼번에 놓는다. 끝은
     * 늘 BOTH_SOLVED다. 경우마다 점수 규칙을 하나씩 본다. 점수가 낮은 쪽, 점수가 같으면 먼저 맞힌 쪽, 맞힌 시각까지 같으면 무승부.
     */
    private Prepared bothSolveAtOnce(int round) throws Exception {
        Round r = newRound();
        Instant t = r.startsAt();
        long hostRight;
        long guestRight;
        Instant now;
        Long winner;
        switch (Scenario.S1_BOTH_SOLVE_AT_ONCE.caseOf(round)) {
            case 0 -> { // 10초 대 12초: 방장이 이긴다
                hostRight = pending(r.host(), r.battleId(), t.plusSeconds(10));
                guestRight = pending(r.guest(), r.battleId(), t.plusSeconds(12));
                now = t.plusSeconds(20);
                winner = r.host().id();
            }
            case 1 -> { // 방장은 5초에 틀리고 10초에 맞혀 310, 상대는 310초에 맞혀 310: 먼저 맞힌 방장이 이긴다
                judgeNow(pending(r.host(), r.battleId(), t.plusSeconds(5)), Verdict.WA);
                hostRight = pending(r.host(), r.battleId(), t.plusSeconds(10));
                guestRight = pending(r.guest(), r.battleId(), t.plusSeconds(310));
                now = t.plusSeconds(320);
                winner = r.host().id();
            }
            default -> { // 둘 다 15초: 무승부
                hostRight = pending(r.host(), r.battleId(), t.plusSeconds(15));
                guestRight = pending(r.guest(), r.battleId(), t.plusSeconds(15));
                now = t.plusSeconds(20);
                winner = null;
            }
        }
        clock.advanceTo(now);
        List<Request> requests = new ArrayList<>();
        repeat(requests, 5, judge(hostRight, Verdict.AC));
        repeat(requests, 5, judge(guestRight, Verdict.AC));
        fillWithChecks(requests, r.battleId(), REQUESTS);
        return new Prepared(Scenario.S1_BOTH_SOLVE_AT_ONCE, r, now, requests,
                List.of(new Judge(hostRight, Verdict.AC), new Judge(guestRight, Verdict.AC)),
                Expected.finished(FinishReason.BOTH_SOLVED, winner));
    }

    /**
     * S2. 종료 시각 정각. 방장이 시간 안에 낸 정답의 결과(중복 배달 넷 더), 확인 85개, 상대의 기권 10개가 겹친다. 기권은 종료
     * 시각부터 받지 않으므로 모두 거절된다. 상대가 맞힌 적이 없으면 시간 종료로 방장이 이기고, 이미 맞혔다면 둘 다 맞힘이다.
     * 세 번째 경우는 방장의 정답이 종료 1초 전에 들어온 것이다.
     */
    private Prepared solveAtTimeUp(int round) throws Exception {
        Round r = newRound();
        Instant t = r.startsAt();
        int kind = Scenario.S2_SOLVE_AT_TIME_UP.caseOf(round);
        long hostRight = pending(r.host(), r.battleId(),
                kind == 2 ? r.endsAt().minusSeconds(1) : r.endsAt().minusSeconds(60));
        boolean guestSolvedEarlier = kind == 1;
        if (guestSolvedEarlier) {
            long guestRight = pending(r.guest(), r.battleId(), t.plusSeconds(100));
            clock.advanceTo(t.plusSeconds(200));
            judgeNow(guestRight, Verdict.AC); // 방장의 정답이 채점 중이라 조기 종료하지 않는다
        }
        clock.advanceTo(r.endsAt());
        List<Request> requests = new ArrayList<>();
        repeat(requests, 5, judge(hostRight, Verdict.AC));
        repeat(requests, 10, forfeit(r.guest(), r.battleId()));
        fillWithChecks(requests, r.battleId(), REQUESTS);
        return new Prepared(Scenario.S2_SOLVE_AT_TIME_UP, r, r.endsAt(), requests,
                List.of(new Judge(hostRight, Verdict.AC), new Forfeit(r.guest().id())),
                guestSolvedEarlier
                        ? Expected.finished(FinishReason.BOTH_SOLVED, r.guest().id())
                        : Expected.finished(FinishReason.TIME_UP, r.host().id()));
    }

    /**
     * S3. 시간이 끝났고 두 사람 모두 채점 중인 제출이 있어 FINISHING이다. 남은 결과 둘과 확인 98개를 한꺼번에 놓는다. 마지막
     * 결과가 반영된 뒤에만 끝나야 하고(정답지), 끝났을 때의 성적이 소식과 같아야 한다. 경우는 방장 AC와 상대 WA(방장 승),
     * 둘 다 AC(먼저 낸 방장 승), 방장 CE와 상대 WA(무승부)다.
     */
    private Prepared resultsArriveWhileFinishing(int round) throws Exception {
        Round r = newRound();
        int kind = Scenario.S3_FINISHING.caseOf(round);
        long hostLast = pending(r.host(), r.battleId(), r.endsAt().minusSeconds(100));
        long guestLast = pending(r.guest(), r.battleId(), r.endsAt().minusSeconds(50));
        Verdict hostVerdict = kind == 2 ? Verdict.CE : Verdict.AC;
        Verdict guestVerdict = kind == 1 ? Verdict.AC : Verdict.WA;
        clock.advanceTo(r.endsAt());
        referee.checkInNewTransaction(r.battleId());
        requireStatus(r.battleId(), BattleStatus.FINISHING);
        List<Request> requests = new ArrayList<>();
        requests.add(judge(hostLast, hostVerdict));
        requests.add(judge(guestLast, guestVerdict));
        fillWithChecks(requests, r.battleId(), REQUESTS);
        Expected expected = switch (kind) {
            case 0 -> Expected.finished(FinishReason.TIME_UP, r.host().id());
            case 1 -> Expected.finished(FinishReason.BOTH_SOLVED, r.host().id());
            default -> Expected.finished(FinishReason.TIME_UP, null);
        };
        return new Prepared(Scenario.S3_FINISHING, r, r.endsAt(), requests,
                List.of(new Judge(hostLast, hostVerdict), new Judge(guestLast, guestVerdict)), expected);
    }

    /**
     * S4. 종료 시각 전. 두 사람의 기권 열 개씩, 두 사람의 결과(중복 배달 둘씩 더), 확인 74개가 한꺼번에 온다. 어느 쪽이 먼저
     * 잡느냐에 따라 기권(상대 승)이나 둘 다 맞힘, 따라잡을 수 없음 중 하나로 끝나는데, 그 하나가 직렬 순서의 결과여야 한다.
     * 경우는 둘이다. 첫 경우는 상대의 결과가 AC, 두 번째 경우는 WA다.
     */
    private Prepared forfeitsResultsAndChecksAtOnce(int round) throws Exception {
        Round r = newRound();
        Instant t = r.startsAt();
        long hostRight = pending(r.host(), r.battleId(), t.plusSeconds(10));
        long guestLast = pending(r.guest(), r.battleId(), t.plusSeconds(12));
        Verdict guestVerdict = Scenario.S4_MIXED.caseOf(round) == 1 ? Verdict.WA : Verdict.AC;
        clock.advanceTo(t.plusSeconds(20));
        List<Request> requests = new ArrayList<>();
        repeat(requests, 10, forfeit(r.host(), r.battleId()));
        repeat(requests, 10, forfeit(r.guest(), r.battleId()));
        repeat(requests, 3, judge(hostRight, Verdict.AC));
        repeat(requests, 3, judge(guestLast, guestVerdict));
        fillWithChecks(requests, r.battleId(), REQUESTS);
        return new Prepared(Scenario.S4_MIXED, r, t.plusSeconds(20), requests,
                List.of(new Judge(hostRight, Verdict.AC), new Judge(guestLast, guestVerdict),
                        new Forfeit(r.host().id()), new Forfeit(r.guest().id())),
                Expected.finishedSomehow());
    }

    /**
     * S6. 확인도 기권도 없이 채점 결과 둘만 장벽 하나로 한꺼번에 놓는다. 둘은 정말로 겹친다(연결 풀을 기다리지 않는다). 두 결과가
     * 모두 반영돼야 끝낼 수 있는 판이고, 둘 중 적어도 하나는 상대를 채점 중으로 보면 "바꿀 것이 없다"로 정한다. 결과가 그때도
     * 대결 행을 쥐지 않으면 둘 다 상대를 채점 중으로 본 채 커밋해서 판 뒤의 확인이 끝낸다(BattleFinisher#reviewResult).
     * <ul>
     *   <li>경우 0: 시간이 끝나 FINISHING이다. 방장의 마지막 제출은 CE(벌점 없음), 상대의 것은 WA다. TIME_UP, 무승부.</li>
     *   <li>경우 1: 상대가 5초에 맞혀 두었다. 방장이 10초에 낸 WA와 20초에 낸 AC의 결과가 같이 온다. AC 쪽은 앞의 WA를 채점 중으로
     *       보면 점수를 셀 수 없다. 둘 다 맞혔으니 BOTH_SOLVED이고, 5초인 상대가 320초인 방장을 이긴다.</li>
     *   <li>경우 2: 방장이 10초에 낸 제출은 채점 요청이 DLQ로 가 SYSTEM_ERROR로 끝나고(JudgeResultService#giveUp, 벌점 없음),
     *       20초에 낸 제출은 AC다. 상대는 낸 것이 없다. 방장이 20초로 맞혔고 상대가 지금(30초) 맞혀도 30초라
     *       OPPONENT_CANNOT_WIN, 방장 승.</li>
     * </ul>
     */
    private Prepared twoResultsAtOnce(int round) throws Exception {
        Round r = newRound();
        Instant t = r.startsAt();
        List<Request> requests = new ArrayList<>();
        List<Op> ops;
        Instant now;
        Expected expected;
        switch (Scenario.S6_TWO_RESULTS_AT_ONCE.caseOf(round)) {
            case 0 -> {
                long hostLast = pending(r.host(), r.battleId(), r.endsAt().minusSeconds(100));
                long guestLast = pending(r.guest(), r.battleId(), r.endsAt().minusSeconds(50));
                now = clock.advanceTo(r.endsAt());
                referee.checkInNewTransaction(r.battleId());
                requireStatus(r.battleId(), BattleStatus.FINISHING);
                requests.add(judge(hostLast, Verdict.CE));
                requests.add(judge(guestLast, Verdict.WA));
                ops = List.of(new Judge(hostLast, Verdict.CE), new Judge(guestLast, Verdict.WA));
                expected = Expected.finished(FinishReason.TIME_UP, null);
            }
            case 1 -> {
                long guestRight = pending(r.guest(), r.battleId(), t.plusSeconds(5));
                long hostWrong = pending(r.host(), r.battleId(), t.plusSeconds(10));
                long hostRight = pending(r.host(), r.battleId(), t.plusSeconds(20));
                now = clock.advanceTo(t.plusSeconds(30));
                judgeNow(guestRight, Verdict.AC); // 방장의 제출이 채점 중이라 끝나지 않는다
                requireStatus(r.battleId(), BattleStatus.IN_PROGRESS);
                requests.add(judge(hostWrong, Verdict.WA));
                requests.add(judge(hostRight, Verdict.AC));
                ops = List.of(new Judge(hostWrong, Verdict.WA), new Judge(hostRight, Verdict.AC));
                expected = Expected.finished(FinishReason.BOTH_SOLVED, r.guest().id());
            }
            default -> {
                long hostGivenUp = pending(r.host(), r.battleId(), t.plusSeconds(10));
                long hostRight = pending(r.host(), r.battleId(), t.plusSeconds(20));
                now = clock.advanceTo(t.plusSeconds(30));
                requests.add(giveUp(hostGivenUp));
                requests.add(judge(hostRight, Verdict.AC));
                ops = List.of(new Judge(hostGivenUp, Verdict.SYSTEM_ERROR), new Judge(hostRight, Verdict.AC));
                expected = Expected.finished(FinishReason.OPPONENT_CANNOT_WIN, r.host().id());
            }
        }
        return new Prepared(Scenario.S6_TWO_RESULTS_AT_ONCE, r, now, requests, ops, expected);
    }

    // ---- 판 돌리기 ----

    /**
     * S1~S4와 S6의 판을 돌린다. 요청을 장벽 하나로 한꺼번에 놓고, 다 끝나면 확인을 한 번 더 한 뒤 끝 상태와 끝낸 쪽을 살핀다.
     * 판을 시작할 때의 대결 상태와 제출이 정답지의 처음 상태다. 요청의 순서는 round로 섞는다.
     */
    Observation run(Prepared prepared, int round) throws Exception {
        Round r = prepared.round();
        int expectedRequests = prepared.scenario().requests();
        if (prepared.requests().size() != expectedRequests) {
            throw new IllegalStateException(
                    "A round of " + prepared.scenario() + " has " + expectedRequests + " requests, got "
                            + prepared.requests().size());
        }
        Battle start = repository.find(r.battleId()).orElseThrow();
        List<BattleSubmission> startSubmissions = repository.findSubmissions(r.battleId());
        List<Request> requests = new ArrayList<>(prepared.requests());
        Collections.shuffle(requests, new Random(round));
        Counters before = counters();
        Started started = start(requests);
        List<Timed> timed = started.await();
        Counters spent = counters().minus(before);
        checkAfterTheRace(r.battleId());
        return observe(label(prepared.scenario(), round), prepared, start.status(), startSubmissions,
                new Race(timed, Started.wallNanos(started.releasedAt().get(), timed), spent, finishedBy(r.battleId())));
    }

    /**
     * S5의 첫 단계 결과. 대결은 FINISHING이어야 하고(순진한 방법은 아니다), 받은 제출의 채점은 붙잡혀 있다.
     *
     * @param waiting      판과 판 뒤의 확인이 끝난 뒤 살핀 것
     * @param submissionId 종료 시각 1ms 전에 받은 제출
     * @param judging      그 제출의 채점을 붙잡아 둔 래치. 풀면 FakeWorker가 AC를 보낸다
     * @param whenJudged   결과가 반영된 뒤에 바라는 끝
     */
    record LastMoment(Observation waiting, long submissionId, CountDownLatch judging, Expected whenJudged) {
    }

    /**
     * S5. 종료 시각 1ms 전에 방장이 제출한다. 그 트랜잭션은 대결 행을 잠그고 제출을 넣은 뒤 커밋하지 않고 기다린다. 시계를 종료
     * 시각으로 돌리고 확인 99개를 놓는다. 그중 하나가 대결 행을 기다리기 시작한 것을 본 뒤에(잠그지 않는 방법이면 제출이 보이지
     * 않는 채 읽고 정한 뒤다) 제출을 커밋한다. 받은 제출을 무시한 시간 종료가 아니라 FINISHING이어야 한다. 경우는 둘이다. 첫
     * 경우는 상대가 아무것도 내지 않은 대결이고, 두 번째 경우는 상대가 이미 맞혀 둔 대결이다(그래서 제출을 무시하면 상대가 이기는
     * TIME_UP이 된다). 제출은 지금 방법대로 한다({@link #use}).
     */
    LastMoment raceAtTheLastMoment(int round) throws Exception {
        Round r = newRound();
        Expected whenJudged = Expected.finished(FinishReason.TIME_UP, r.host().id());
        if (Scenario.S5_SUBMIT_AT_THE_LAST_MOMENT.caseOf(round) == 1) {
            // 상대가 50초에 틀리고 100초에 맞혀 400점이다. 200초인 지금 방장이 맞히면 200점이라 아직 이길 수 있어 이어진다.
            clock.advanceTo(r.startsAt().plusSeconds(200));
            judgeNow(pending(r.guest(), r.battleId(), r.startsAt().plusSeconds(50)), Verdict.WA);
            judgeNow(pending(r.guest(), r.battleId(), r.startsAt().plusSeconds(100)), Verdict.AC);
            requireStatus(r.battleId(), BattleStatus.IN_PROGRESS);
            // 방장이 종료 직전에 맞혀도 1799초라 400점인 상대가 이긴다.
            whenJudged = Expected.finished(FinishReason.BOTH_SOLVED, r.guest().id());
        }
        List<BattleSubmission> before = repository.findSubmissions(r.battleId());
        Instant lastMoment = r.endsAt().minusMillis(1);
        clock.advanceTo(lastMoment);
        String code = FakeWorker.uniqueCode("last-moment");
        CountDownLatch judging = holdJudging(code);
        HeldTransaction submit = openSubmit(r.host(), r.battleId(), code, variant.submitBumpsVersion());
        clock.advanceTo(r.endsAt());

        List<Request> checks = new ArrayList<>();
        fillWithChecks(checks, r.battleId(), Scenario.S5_SUBMIT_AT_THE_LAST_MOMENT.requests());
        Counters countersBefore = counters();
        Started started = start(checks);
        awaitWaitingForTheBattleRow(r.battleId(), submit.connectionId());
        submit.commit();
        List<Timed> timed = started.await();
        long committedAt = submit.await();
        Counters spent = counters().minus(countersBefore);
        long releasedAt = started.releasedAt().get();
        long wallNanos = Math.max(Started.wallNanos(releasedAt, timed), committedAt - releasedAt);
        checkAfterTheRace(r.battleId());

        Prepared prepared = new Prepared(Scenario.S5_SUBMIT_AT_THE_LAST_MOMENT, r, r.endsAt(), checks,
                List.of(new Submit(submit.submissionId(), r.host().id(), lastMoment)), Expected.waitingForTheResult());
        Observation waiting = observe(label(prepared.scenario(), round), prepared, BattleStatus.IN_PROGRESS, before,
                new Race(timed, wallNanos, spent, finishedBy(r.battleId())));
        return new LastMoment(waiting, submit.submissionId(), judging, whenJudged);
    }

    /**
     * S5의 두 번째 단계. 붙잡아 둔 채점을 풀어 결과(AC)가 오게 한다. FINISHING이던 대결은 그 결과를 반영하는 쪽이 끝내야 한다
     * (스케줄러는 멈춰 있다). 결과가 반영됐는데도 끝나지 않았으면 확인을 한 번 더 한다. 첫 단계에서 이미 끝난 대결(순진한
     * 방법)이면 결과가 반영되기만 기다리고 null을 돌려준다.
     *
     * <p>끝낸 쪽은 스레드 이름이 아니라 DB로 가린다. 이 결과는 RabbitMQ를 거쳐 리스너의 스레드가 반영하기 때문이다. 결과(DONE)와
     * 끝내기는 한 트랜잭션에서 함께 커밋되므로, DONE이 보일 때 이미 FINISHED면 그 결과가 끝낸 것이다.
     */
    @Nullable Observation finishAfterTheLastMoment(LastMoment lastMoment) throws Exception {
        Round r = lastMoment.waiting().round();
        Battle waiting = repository.find(r.battleId()).orElseThrow();
        List<BattleSubmission> waitingSubmissions = repository.findSubmissions(r.battleId());
        lastMoment.judging().countDown();
        await().pollInterval(Duration.ofMillis(10)).atMost(BattleClient.TIMEOUT)
                .until(() -> repository.findSubmissions(r.battleId()).stream()
                        .allMatch(submission -> submission.status() == SubmissionStatus.DONE));
        if (waiting.status() != BattleStatus.FINISHING) {
            return null;
        }
        // 결과를 반영한 트랜잭션이 끝내기까지 함께 커밋한다. 종료 소식은 그 커밋 뒤에 같은 스레드에서 나가서 조금 늦을 수 있다.
        FinishedBy finishedBy;
        if (isFinished(r.battleId())) {
            await().pollInterval(Duration.ofMillis(10)).atMost(BattleClient.TIMEOUT)
                    .until(() -> !messages.toBattle(r.battleId(), "BATTLE_FINISHED").isEmpty());
            finishedBy = FinishedBy.RESULT;
        } else {
            checkAfterTheRace(r.battleId()); // 결과가 끝내지 못했다. 1초 뒤의 스케줄러가 할 일이다.
            finishedBy = isFinished(r.battleId()) ? FinishedBy.CHECK_AFTER_RACE : FinishedBy.NONE;
        }
        Prepared prepared = new Prepared(Scenario.S5_SUBMIT_AT_THE_LAST_MOMENT, r, r.endsAt(), List.of(),
                List.of(new Judge(lastMoment.submissionId(), Verdict.AC)), lastMoment.whenJudged());
        return observe(lastMoment.waiting().label() + " result", prepared, BattleStatus.FINISHING, waitingSubmissions,
                new Race(List.of(), 0, Counters.NONE, finishedBy));
    }

    /**
     * 판 뒤의 확인. 1초 뒤에 스케줄러가 할 일을 대신한다. 끝낸 쪽을 가릴 수 있게 {@link #AFTER_RACE_CHECK_THREAD}라는 이름으로
     * 돌리고, 스레드의 이름은 되돌려 둔다.
     */
    void checkAfterTheRace(long battleId) {
        Thread thread = Thread.currentThread();
        String name = thread.getName();
        thread.setName(AFTER_RACE_CHECK_THREAD);
        try {
            referee.checkInNewTransaction(battleId);
        } finally {
            thread.setName(name);
        }
    }

    /** 지금까지 이 대결을 끝낸 쪽. 종료 소식을 보낸 스레드로 가린다({@link FinishedBy#of}). */
    FinishedBy finishedBy(long battleId) {
        return FinishedBy.of(messages.sendersToBattle(battleId, "BATTLE_FINISHED"));
    }

    private String label(Scenario scenario, int round) {
        return variant + " " + scenario + " round " + round;
    }

    /** 요청을 모두 같은 때 시작하게 한다(장벽). 장벽이 열린 때와, 요청마다 시작하고 끝난 때를 잰다. */
    private Started start(List<Request> requests) {
        AtomicLong releasedAt = new AtomicLong();
        CyclicBarrier barrier = new CyclicBarrier(requests.size(), () -> releasedAt.set(System.nanoTime()));
        List<Future<Timed>> futures = new ArrayList<>();
        for (Request request : requests) {
            futures.add(executor.submit(() -> {
                barrier.await();
                long startedAt = System.nanoTime();
                String response = call(request);
                long finishedAt = System.nanoTime();
                return new Timed(request.kind(), response, finishedAt - startedAt, finishedAt);
            }));
        }
        return new Started(futures, releasedAt);
    }

    /**
     * 요청 하나를 지금 스레드에서 부른다. 그동안 스레드에 요청의 종류로 이름을 붙이고({@link Kind#threadName}) 끝나면 되돌린다.
     * 종료 소식은 커밋된 뒤 같은 스레드에서 나가므로, 그 이름으로 끝낸 쪽을 가린다({@link FinishedBy}). 예외는 던지지 않고
     * {@link #FAILED}로 시작하는 응답으로 바꾼다. 완성 조건은 그 판을 틀린 판으로 보고(실패 메시지에 예외가 나온다), 실험은 센다.
     * 예외의 자세한 내용은 로그에 남긴다.
     */
    static String call(Request request) {
        Thread thread = Thread.currentThread();
        String name = thread.getName();
        thread.setName(request.kind().threadName());
        try {
            return request.action().call();
        } catch (Exception e) {
            log.warn("A {} request of the race failed", request.kind(), e);
            return FAILED + e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            thread.setName(name);
        }
    }

    /**
     * 요청 하나가 한 일.
     *
     * @param nanos      장벽을 지난 뒤 끝날 때까지 걸린 시간. 연결 풀에서 기다린 시간과 잠금을 기다린 시간이 들어 있다
     * @param finishedAt 끝난 때(System.nanoTime)
     */
    record Timed(Kind kind, String response, long nanos, long finishedAt) {
    }

    /** 장벽 앞에 세운 요청들. */
    private record Started(List<Future<Timed>> futures, AtomicLong releasedAt) {

        List<Timed> await() throws Exception {
            List<Timed> timed = new ArrayList<>();
            for (Future<Timed> future : futures) {
                timed.add(future.get(ROUND_TIMEOUT.toSeconds(), TimeUnit.SECONDS));
            }
            return timed;
        }

        /** 장벽이 열린 때부터 마지막 요청이 끝날 때까지. */
        static long wallNanos(long releasedAt, List<Timed> timed) {
            return timed.stream().mapToLong(Timed::finishedAt).max().orElse(releasedAt) - releasedAt;
        }
    }

    /**
     * 한꺼번에 놓은 요청들이 한 일.
     *
     * @param requests   요청마다의 종류, 응답, 걸린 시간
     * @param wallNanos  장벽이 열린 때부터 마지막 요청이 끝날 때까지(S5는 열어 둔 제출의 커밋까지)
     * @param spent      그동안 늘어난 잠금 수와 끝내기 방법의 수({@link Counters})
     * @param finishedBy 판 뒤의 확인까지 마친 뒤 대결을 끝낸 쪽. S5의 두 번째 단계는 결과를 반영한 쪽이나 그 뒤의 확인이다
     */
    record Race(List<Timed> requests, long wallNanos, Counters spent, FinishedBy finishedBy) {
    }

    // ---- 살피기 ----

    /** 판에서 틀린 것. 완성 조건에서는 하나도 없어야 하고, 실험은 종류별로 센다. */
    enum Violation {
        /** 요청이 예외로 끝났다(예: 데드락으로 롤백됐다). */
        FAILED_REQUEST,
        /** 기권이 둘 이상 받아들여졌다. */
        MORE_THAN_ONE_FORFEIT,
        /** 기권의 답이 받아들임, BATTLE_OVER, BATTLE_BUSY 중 하나가 아니다. */
        UNEXPECTED_FORFEIT_RESPONSE,
        /**
         * 낙관적 락의 기권이 시도를 다 써서 409(BATTLE_BUSY)를 받았다. 끝 상태가 틀린 것은 아니고 다시 누르면 된다. 그래도 이 판들에서는
         * 나오지 않아야 하므로 완성 조건은 틀린 것으로 본다. 실험은 비용으로 센다.
         */
        BUSY_FORFEIT,
        /** 끝 상태가 같은 일을 어떤 순서로 하나씩 해도 나오지 않는 것이다. */
        NOT_SERIAL,
        /** 끝 상태가 상황을 차린 쪽이 바란 것({@link Expected})과 다르다. */
        NOT_EXPECTED,
        /** 시간 안에 받은 제출이 아직 채점 중인데 시간 종료(TIME_UP)나 따라잡을 수 없음으로 끝났다. */
        PREMATURE_FINISH,
        /** 끝났는데 종료 소식이 없다. */
        NO_FINISH_MESSAGE,
        /** 종료 소식이 둘 이상 나갔다. */
        DUPLICATE_FINISH_MESSAGE,
        /** 종료 소식의 이유, 승자, 성적이 DB와 다르다. */
        MESSAGE_DIFFERS_FROM_DB,
        /** 끝나지 않았는데 종료 소식이 나갔다. */
        MESSAGE_WHILE_RUNNING
    }

    /**
     * 판이 끝난 뒤 살핀 것.
     *
     * @param battle         DB의 대결 행
     * @param actual         DB의 끝 상태. 정답지와 같은 모양이다
     * @param serial         같은 일을 한 줄로 세워 하나씩 했을 때 나올 수 있는 끝 상태
     * @param finishMessages 이 대결로 보낸 종료 소식(BATTLE_FINISHED)
     */
    record Observation(String label, Round round, Expected expected, Battle battle, Outcome actual, Set<Outcome> serial,
            List<Map<String, Object>> finishMessages, Race race) {

        List<String> responses() {
            return race.requests().stream().map(Timed::response).toList();
        }

        /** 받아들여진 기권의 응답. */
        List<String> acceptedForfeits() {
            return responses().stream().filter(response -> response.startsWith(FORFEITED_BY)).toList();
        }

        /** 틀린 것과 그 내용. 없으면 빈 맵이다. */
        Map<Violation, String> violations() {
            Map<Violation, String> violations = new EnumMap<>(Violation.class);
            List<String> responses = responses();
            List<String> failed = responses.stream().filter(response -> response.startsWith(FAILED)).toList();
            if (!failed.isEmpty()) {
                violations.put(Violation.FAILED_REQUEST, failed.size() + " request(s), first: " + failed.getFirst());
            }
            List<String> accepted = acceptedForfeits();
            if (accepted.size() > 1) {
                violations.put(Violation.MORE_THAN_ONE_FORFEIT, accepted.toString());
            }
            long busy = responses.stream().filter((REFUSED + ErrorCode.BATTLE_BUSY)::equals).count();
            if (busy > 0) {
                violations.put(Violation.BUSY_FORFEIT, busy + " forfeit(s) answered " + ErrorCode.BATTLE_BUSY);
            }
            List<String> unexpected = responses.stream()
                    .filter(response -> response.startsWith(REFUSED))
                    .filter(response -> !response.equals(REFUSED + ErrorCode.BATTLE_OVER)
                            && !response.equals(REFUSED + ErrorCode.BATTLE_BUSY))
                    .toList();
            if (!unexpected.isEmpty()) {
                violations.put(Violation.UNEXPECTED_FORFEIT_RESPONSE, unexpected.toString());
            }
            if (!serial.contains(actual)) {
                violations.put(Violation.NOT_SERIAL, actual + " is not the outcome of any serial order of the same requests:"
                        + SerialOracle.describe(serial));
            }
            if (!expected.matches(actual)) {
                violations.put(Violation.NOT_EXPECTED, "expected " + expected + " but was " + actual);
            }
            List<SubmissionState> stillJudged = pendingAtTheFinish();
            if (!stillJudged.isEmpty()) {
                violations.put(Violation.PREMATURE_FINISH,
                        "finished as " + battle.finishReason() + " while " + stillJudged + " was still being judged");
            }
            if (battle.status() != BattleStatus.FINISHED) {
                if (!finishMessages.isEmpty()) {
                    violations.put(Violation.MESSAGE_WHILE_RUNNING, battle.status() + " but sent " + finishMessages);
                }
                return violations;
            }
            if (finishMessages.isEmpty()) {
                violations.put(Violation.NO_FINISH_MESSAGE, "finished as " + battle.finishReason() + " without a message");
                return violations;
            }
            if (finishMessages.size() > 1) {
                violations.put(Violation.DUPLICATE_FINISH_MESSAGE, finishMessages.size() + " messages: " + finishMessages);
            }
            Map<String, Object> message = finishMessages.getFirst();
            List<Standing> standingsInMessage = list(message, "participants").stream()
                    .map(participant -> new Standing(longOf(participant, "userId"),
                            ((Number) participant.get("wrongCount")).intValue(),
                            (Boolean) participant.get("solved"),
                            participant.get("scoreSeconds") == null
                                    ? null
                                    : ((Number) participant.get("scoreSeconds")).intValue()))
                    .toList();
            boolean same = String.valueOf(battle.finishReason()).equals(message.get("finishReason"))
                    && Objects.equals(longOrNull(message.get("winnerUserId")), battle.winnerUserId())
                    && standingsInMessage.equals(actual.participants());
            if (!same) {
                violations.put(Violation.MESSAGE_DIFFERS_FROM_DB, "message " + message.get("finishReason") + " winner "
                        + message.get("winnerUserId") + " " + standingsInMessage + " but DB " + battle.finishReason()
                        + " winner " + battle.winnerUserId() + " " + actual.participants());
            }
            return violations;
        }

        /**
         * 끝난 대결인데 끝내기 규칙이 기다려야 했던 제출이 아직 채점 중이면 그 제출들. 시간 종료는 누구의 것이든, 따라잡을 수
         * 없음은 진 사람의 것이 채점 중이면 안 된다(그것이 정답일 수 있다). 대결 제출은 모두 종료 시각 전에 받은 것이다.
         */
        List<SubmissionState> pendingAtTheFinish() {
            if (battle.status() != BattleStatus.FINISHED || battle.finishReason() == null) {
                return List.of();
            }
            List<SubmissionState> pending = actual.submissions().stream().filter(state -> !state.done()).toList();
            return switch (battle.finishReason()) {
                case TIME_UP -> pending;
                case OPPONENT_CANNOT_WIN -> pending.stream()
                        .filter(state -> !Objects.equals(state.userId(), battle.winnerUserId()))
                        .toList();
                case BOTH_SOLVED, FORFEIT, CANCELLED -> List.of();
            };
        }
    }

    /**
     * 판이 끝난 뒤의 DB와 종료 소식을 살핀다. 정답지는 startStatus와 startSubmissions에서 prepared의 일을 모든 순서로 해 본다.
     * 받아들여진 기권은 race의 응답에서 읽는다.
     */
    Observation observe(String label, Prepared prepared, BattleStatus startStatus,
            List<BattleSubmission> startSubmissions, Race race) {
        Round r = prepared.round();
        List<String> accepted = race.requests().stream()
                .map(Timed::response)
                .filter(response -> response.startsWith(FORFEITED_BY))
                .toList();
        Long forfeitedBy = accepted.isEmpty() ? null : Long.valueOf(accepted.getFirst().substring(FORFEITED_BY.length()));
        Battle battle = repository.find(r.battleId()).orElseThrow();
        Outcome actual = SerialOracle.actual(battle, forfeitedBy, repository.findSubmissions(r.battleId()),
                repository.findParticipants(r.battleId()));
        Set<Outcome> serial = oracle(r, prepared.now()).outcomes(startStatus, startSubmissions, prepared.ops());
        return new Observation(label, r, prepared.expected(), battle, actual, serial,
                messages.toBattle(r.battleId(), "BATTLE_FINISHED"), race);
    }

    SerialOracle oracle(Round r, Instant now) {
        return new SerialOracle(BattleScoring.of(properties), r.startsAt(), r.endsAt(), now, r.host().id(), r.guest().id());
    }

    // ---- 잴 것 ----

    /**
     * 판 앞뒤에 읽어 빼면 그 판 동안 늘어난 만큼이 되는 수. 잠금 수는 MySQL 전체의 값이라서, 1초마다 도는 스케줄러를 멈춰 두고
     * 판 앞뒤의 차이로 본다.
     *
     * @param rowLockWaits      InnoDB가 행 잠금을 기다린 횟수(SHOW GLOBAL STATUS의 Innodb_row_lock_waits)
     * @param rowLockTimeMillis 행 잠금을 기다린 시간의 합(Innodb_row_lock_time, ms)
     * @param deadlocks         InnoDB가 찾아 풀어 준 데드락 수(information_schema.INNODB_METRICS의 lock_deadlocks)
     * @param poolAcquires      연결 풀이 연결을 빌려준 횟수. 잴 수 없으면 -1이다
     * @param poolAcquireNanos  그때마다 기다린 시간의 합. 잴 수 없으면 -1이다
     */
    record Counters(FinishStats.Snapshot stats, long rowLockWaits, long rowLockTimeMillis, long deadlocks,
            long poolAcquires, long poolAcquireNanos) {

        static final Counters NONE = new Counters(new FinishStats.Snapshot(0, 0, 0, 0, 0), 0, 0, 0, -1, -1);

        Counters minus(Counters earlier) {
            boolean pool = poolAcquires >= 0 && earlier.poolAcquires >= 0;
            return new Counters(stats.minus(earlier.stats), rowLockWaits - earlier.rowLockWaits,
                    rowLockTimeMillis - earlier.rowLockTimeMillis, deadlocks - earlier.deadlocks,
                    pool ? poolAcquires - earlier.poolAcquires : -1,
                    pool ? poolAcquireNanos - earlier.poolAcquireNanos : -1);
        }
    }

    Counters counters() {
        Map<String, Long> status = new HashMap<>();
        for (Map<String, Object> row : observer.queryForList("SHOW GLOBAL STATUS LIKE 'Innodb_row_lock%'")) {
            status.put((String) row.get("Variable_name"), Long.valueOf(String.valueOf(row.get("Value"))));
        }
        Long deadlocks = observer.queryForObject(
                "SELECT `COUNT` FROM information_schema.INNODB_METRICS WHERE NAME = 'lock_deadlocks'", Long.class);
        return new Counters(stats.snapshot(),
                status.getOrDefault("Innodb_row_lock_waits", 0L),
                status.getOrDefault("Innodb_row_lock_time", 0L),
                deadlocks == null ? 0 : deadlocks,
                poolAcquire == null ? -1 : poolAcquire.count(),
                poolAcquire == null ? -1 : (long) poolAcquire.totalTime(TimeUnit.NANOSECONDS));
    }

    /** 연결 풀에서 기다린 시간을 잴 수 있는지(Micrometer의 Hikari 타이머가 있는지). */
    boolean measuresPoolWaits() {
        return poolAcquire != null;
    }

    /** 들여다보는 연결(root)로 읽는다. 실험이 MySQL의 버전과 설정을 적을 때 쓴다. */
    JdbcTemplate observer() {
        return observer;
    }

    // ---- 요청 ----

    /** 1초마다 도는 스케줄러가 대결 하나에 하는 확인. */
    Request check(long battleId) {
        return new Request(Kind.CHECK, () -> {
            referee.checkInNewTransaction(battleId);
            return TICKED;
        });
    }

    /** 워커가 보낸 채점 결과(DONE)를 반영한다. 큐를 거치지 않을 뿐 받는 쪽의 경로(JudgeResultService)는 그대로다. */
    Request judge(long submissionId, Verdict verdict) {
        return new Request(Kind.JUDGE, () -> {
            judgeNow(submissionId, verdict);
            return JUDGED;
        });
    }

    /**
     * 채점 요청이 배달 한도를 넘어 DLQ로 간 제출을 SYSTEM_ERROR로 끝낸다(JudgeResultService#giveUp, 큐만 거치지 않는다). 벌점이
     * 없는 결과라서 성적을 바꾸지 않을 때가 많다.
     */
    Request giveUp(long submissionId) {
        return new Request(Kind.JUDGE, () -> {
            judgeResultService.giveUp(submissionId);
            return JUDGED;
        });
    }

    /** 기권. 받아들여지면 FORFEITED_BY와 기권한 사람, 거절되면 REFUSED와 에러 코드를 돌려준다. */
    Request forfeit(Player player, long battleId) {
        return new Request(Kind.FORFEIT, () -> {
            try {
                battleService.forfeit(player.id(), battleId);
                return FORFEITED_BY + player.id();
            } catch (ApiException e) {
                return REFUSED + e.getErrorCode();
            }
        });
    }

    /**
     * HTTP로 하는 기권(BattleController). 응답은 {@link #forfeit}과 같은 모양이다. 컨트롤러와 예외 처리
     * (GlobalExceptionHandler)까지 거치므로 거절이 409와 problem+json의 code로 나가는지도 본다. 200도 409도 아니면 예외다.
     */
    Request forfeitOverHttp(Player player, long battleId) {
        return new Request(Kind.FORFEIT, () -> {
            MvcResult result = client.forfeit(player, battleId).andReturn();
            int status = result.getResponse().getStatus();
            if (status == HttpStatus.OK.value()) {
                return FORFEITED_BY + player.id();
            }
            Map<String, Object> body = BattleClient.read(result);
            if (status != HttpStatus.CONFLICT.value()) {
                throw new IllegalStateException("The forfeit was answered " + status + ": " + body);
            }
            return REFUSED + body.get("code");
        });
    }

    private static void repeat(List<Request> requests, int times, Request request) {
        for (int i = 0; i < times; i++) {
            requests.add(request);
        }
    }

    /** 요청이 total개가 되도록 확인으로 채운다. */
    private void fillWithChecks(List<Request> requests, long battleId, int total) {
        while (requests.size() < total) {
            requests.add(check(battleId));
        }
    }

    void judgeNow(long submissionId, Verdict verdict) {
        judgeResultService.apply(JudgeResultMessage.done(submissionId, verdict, null, 5, null));
    }

    // ---- 대결과 제출 ----

    Round newRound() throws Exception {
        Player host = client.newPlayer("host");
        Player guest = client.newPlayer("guest");
        long battleId = client.startAndSkipCountdown(host, guest, SLUG);
        Battle battle = repository.find(battleId).orElseThrow();
        return new Round(host, guest, battleId, battle.startsAt(), battle.endsAt());
    }

    /** 채점 중인 대결 제출을 아웃박스 없이 DB에 바로 넣는다(FakeWorker는 모른다). 결과는 테스트가 보낸다. */
    long pending(Player player, long battleId, Instant submittedAt) {
        User user = userRepository.findById(player.id()).orElseThrow();
        Problem problem = problemRepository.findBySlug(SLUG).orElseThrow();
        return submissionRepository.save(
                new Submission(user, problem, FakeWorker.uniqueCode("race"), submittedAt, battleId)).getId();
    }

    /** code의 채점 요청을 FakeWorker가 붙잡게 한다. 돌려준 래치를 풀면 채점해서 AC를 보낸다. */
    CountDownLatch holdJudging(String code) {
        CountDownLatch latch = hold();
        fakeWorker.holdBeforeJudging(code, latch);
        return latch;
    }

    /** 테스트가 풀어 줄 래치. 테스트가 중간에 실패해도 {@link #close}가 푼다. */
    CountDownLatch hold() {
        CountDownLatch latch = new CountDownLatch(1);
        holds.add(latch);
        return latch;
    }

    Participant participant(long battleId, long userId) {
        return repository.findParticipants(battleId).stream()
                .filter(participant -> participant.userId() == userId)
                .findFirst()
                .orElseThrow();
    }

    private boolean isFinished(long battleId) {
        return repository.find(battleId).orElseThrow().status() == BattleStatus.FINISHED;
    }

    /** 판을 차린 뒤 대결이 그 상태인지 본다. 아니면 판을 잘못 차린 것이다. */
    private void requireStatus(long battleId, BattleStatus expected) {
        BattleStatus status = repository.find(battleId).orElseThrow().status();
        if (status != expected) {
            throw new IllegalStateException(
                    "Battle " + battleId + " should be " + expected + " after setting up, but is " + status);
        }
    }

    /** task를 판의 스레드 하나에서 돌린다. */
    <T> Future<T> inBackground(Callable<T> task) {
        return executor.submit(task);
    }

    /** 요청 하나를 판의 스레드 하나에서 부른다({@link #call}). 응답을 돌려준다. */
    Future<String> inBackground(Request request) {
        return executor.submit(() -> call(request));
    }

    // ---- 열어 둔 트랜잭션 ----

    /**
     * 커밋하지 않고 기다리는 트랜잭션(READ COMMITTED). 대결 제출이나 채점 결과 하나를 한 뒤 {@link #commit}을 기다린다.
     *
     * @param transaction  그 트랜잭션. 커밋한 때(System.nanoTime)를 돌려준다
     * @param worked       커밋 앞까지의 일(제출이나 결과 하나)을 마치면 풀리는 래치
     * @param connectionId 그 트랜잭션의 DB 연결 번호(CONNECTION_ID())
     * @param submissionId 넣은 제출이나 결과를 반영한 제출
     */
    record HeldTransaction(Future<Long> transaction, CountDownLatch release, CountDownLatch worked, long connectionId,
            long submissionId) {

        void commit() {
            release.countDown();
        }

        /** 커밋을 기다린다. 커밋한 때(System.nanoTime)를 돌려준다. */
        long await() throws Exception {
            return transaction.get(ROUND_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        }

        /** 커밋 앞까지의 일을 마칠 때까지 기다린다. 일이 예외로 끝났으면 그 예외를 알린다. */
        void awaitWork() throws Exception {
            awaitOrFail(worked, transaction, "The held transaction did not finish its work");
        }
    }

    /**
     * player의 제출 트랜잭션을 연다. bumpVersion이 true면 진짜 제출(BattleService#submit)이고, false면 version을 올리지 않는
     * 순진한 제출이다. 제출을 넣을 때까지 기다렸다가 돌아온다.
     */
    HeldTransaction openSubmit(Player player, long battleId, String code, boolean bumpVersion) throws Exception {
        AtomicLong submissionId = new AtomicLong();
        return holdOpen("submission", null, () -> submissionId.set(bumpVersion
                ? battleService.submit(player.id(), battleId, code).id()
                : NaiveFinishers.submitWithoutVersionBump(repository, battleClock, userRepository,
                        problemRepository, submissionService, player.id(), battleId, code)), submissionId::get, true);
    }

    /**
     * 채점 결과 하나(request, {@link #judge}나 {@link #giveUp})를 바깥 트랜잭션 안에서 하고 커밋하지 않고 기다린다. 결과를
     * 반영하는 트랜잭션(JudgeResultService)은 바깥 트랜잭션에 합류하므로, 결과를 쓰고 대결 확인(BattleReferee#onSubmissionJudged)
     * 까지 마친 뒤 커밋 직전에 멈춘 것과 같다. 확인을 마칠 때까지 기다렸다가 돌아온다. 트랜잭션은 채점 결과의 이름을 붙인
     * 스레드({@link Kind#threadName})에서 돌고 커밋까지 그 이름을 쥐므로, 이 결과가 끝냈으면 {@link FinishedBy#RESULT}다.
     */
    HeldTransaction applyAndHold(Request request, long submissionId) throws Exception {
        return holdResult(request, submissionId, true);
    }

    /**
     * {@link #applyAndHold}와 같은데 결과의 일을 마치기를 기다리지 않고, 트랜잭션이 시작되면 돌아온다. 일이 래치 앞에서 멈추게
     * 만든 테스트가 쓴다(예: 대결 행을 잡는 문장 앞에서 멈추는 저장소). 일을 마치기를 기다리려면
     * {@link HeldTransaction#awaitWork}를 부른다.
     */
    HeldTransaction startAndHold(Request request, long submissionId) throws Exception {
        return holdResult(request, submissionId, false);
    }

    private HeldTransaction holdResult(Request request, long submissionId, boolean waitForWork) throws Exception {
        if (request.kind() != Kind.JUDGE) {
            throw new IllegalArgumentException("Only a judge result can be held open, not " + request.kind());
        }
        return holdOpen("result", Kind.JUDGE.threadName(), () -> {
            try {
                request.action().call();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, () -> submissionId, waitForWork);
    }

    /**
     * work를 새 트랜잭션(READ COMMITTED)에서 하고 커밋하지 않고 기다리게 한다. 트랜잭션이 시작되면(연결 번호를 알면) 돌아온다.
     * waitForWork면 work를 마칠 때까지 기다렸다가 돌아온다.
     *
     * @param threadName   트랜잭션이 커밋할 때까지 스레드에 붙일 이름. null이면 그대로 둔다
     * @param submissionId 돌려줄 제출 번호. waitForWork가 아니면 work를 마치기 전에 읽는다
     */
    private HeldTransaction holdOpen(String what, @Nullable String threadName, Runnable work, LongSupplier submissionId,
            boolean waitForWork) throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch worked = new CountDownLatch(1);
        CountDownLatch release = hold();
        AtomicLong connection = new AtomicLong();
        Future<Long> transaction = executor.submit(() -> {
            Thread thread = Thread.currentThread();
            String name = thread.getName();
            if (threadName != null) {
                thread.setName(threadName);
            }
            try {
                readCommitted().executeWithoutResult(status -> {
                    connection.set(connectionId());
                    started.countDown();
                    work.run();
                    worked.countDown();
                    awaitLatch(release);
                });
                return System.nanoTime();
            } finally {
                thread.setName(name);
            }
        });
        awaitOrFail(started, transaction, "The held " + what + " did not start");
        if (waitForWork) {
            awaitOrFail(worked, transaction, "The held " + what + " did not finish its work");
        }
        return new HeldTransaction(transaction, release, worked, connection.get(), submissionId.getAsLong());
    }

    /** latch가 풀리기를 기다린다. 그 전에 트랜잭션이 예외로 끝났으면 그 예외를, 시간이 다 되면 message를 알린다. */
    private static void awaitOrFail(CountDownLatch latch, Future<?> transaction, String message) throws Exception {
        if (!latch.await(BattleClient.TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
            if (transaction.isDone()) {
                transaction.get(); // 실패했다면 그 예외를 그대로 알린다
            }
            throw new IllegalStateException(message + " within " + BattleClient.TIMEOUT);
        }
    }

    TransactionTemplate readCommitted() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template;
    }

    /** 지금 트랜잭션의 DB 연결 번호. */
    long connectionId() {
        return Objects.requireNonNull(jdbcTemplate.queryForObject("SELECT CONNECTION_ID()", Long.class));
    }

    /**
     * holderConnection이 쥔 battleId의 대결 행 잠금을 다른 연결이 기다리기 시작할 때까지 기다린다
     * ({@link #isWaitingForTheBattleRow}). 잠그지 않는 방법이면 그 쓰기 앞의 읽기와 판정은 이미 끝났다. 1ms마다 들여다본다.
     * 실험이 재는 S5의 시간에는 이 기다림이 들어가므로 짧게 둔다.
     */
    void awaitWaitingForTheBattleRow(long battleId, long holderConnection) {
        await().pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(1)).atMost(BattleClient.TIMEOUT)
                .until(() -> isWaitingForTheBattleRow(battleId, holderConnection));
    }

    /**
     * request가 끝났거나, holderConnection이 쥔 battleId의 대결 행 잠금을 다른 연결이 기다리기 시작할 때까지 기다린다. 대결
     * 행을 잡지 않는 방법(순진한 방법)의 요청은 기다리지 않고 끝나고, 잡는 방법의 요청은 holderConnection이 쥔 행을 기다린다.
     * 어느 쪽이 될지 모를 때 쓴다. 돌아왔는데 request가 끝나지 않았다면 그 요청은 정말 그 잠금을 기다리는 중이다. 1ms마다
     * 들여다본다.
     */
    void awaitDoneOrWaitingForTheBattleRow(Future<?> request, long battleId, long holderConnection) {
        await().pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(1)).atMost(BattleClient.TIMEOUT)
                .until(() -> request.isDone() || isWaitingForTheBattleRow(battleId, holderConnection));
    }

    /**
     * 다른 연결이 지금 holderConnection이 쥔 battleId의 대결 행 잠금을 기다리는지. InnoDB가 보여 주는 잠금 기다림
     * (performance_schema.data_lock_waits)에서, 대결 행(battles의 PRIMARY에서 id가 battleId인 행)을 잡으려다 holderConnection의
     * 잠금 때문에 기다리는 요청을 찾는다.
     *
     * <p>그 행을 바꾸는 문장이 실행 중인지(SHOW PROCESSLIST)만 보면 틀린다. 기다리지 않고 지나가는 짧은 UPDATE도 1ms마다
     * 들여다보면 가끔 걸린다. 그러면 기다리지 않은 요청을 기다린 것으로 보고, 그 요청이 끝나기 전에 다음 단계로 넘어간다.
     * information_schema.INNODB_TRX의 'LOCK WAIT'도 쓰지 않는다. InnoDB는 그 표를 마지막으로 읽은 지 0.1초가 지나야 새로
     * 채우므로, 1ms마다 읽으면 처음 읽은 것만 계속 보인다(MySQL 8.4.13에서 확인했다).
     */
    boolean isWaitingForTheBattleRow(long battleId, long holderConnection) {
        Long waits = observer.queryForObject("""
                SELECT COUNT(*)
                FROM performance_schema.data_lock_waits w
                JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                JOIN performance_schema.threads holding ON holding.THREAD_ID = w.BLOCKING_THREAD_ID
                WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'battles' AND l.INDEX_NAME = 'PRIMARY'
                  AND l.LOCK_DATA = ? AND holding.PROCESSLIST_ID = ?""",
                Long.class, String.valueOf(battleId), holderConnection);
        return waits != null && waits > 0;
    }

    static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(ROUND_TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                throw new IllegalStateException("The test did not release the transaction");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static @Nullable Long longOrNull(@Nullable Object value) {
        return value == null ? null : ((Number) value).longValue();
    }
}
