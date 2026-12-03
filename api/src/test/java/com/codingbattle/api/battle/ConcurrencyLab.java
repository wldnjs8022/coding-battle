package com.codingbattle.api.battle;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.battle.FinishRace.Counters;
import com.codingbattle.api.battle.FinishRace.FinishedBy;
import com.codingbattle.api.battle.FinishRace.Kind;
import com.codingbattle.api.battle.FinishRace.LastMoment;
import com.codingbattle.api.battle.FinishRace.Observation;
import com.codingbattle.api.battle.FinishRace.Violation;
import com.codingbattle.api.battle.FinishRace.Scenario;
import com.codingbattle.api.battle.FinishRace.Timed;
import com.codingbattle.api.battle.FinishRace.Variant;
import com.codingbattle.api.battle.SerialOracle.Outcome;
import com.codingbattle.api.support.ErrorCode;
import com.github.dockerjava.api.model.Info;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootVersion;
import org.springframework.context.ApplicationContext;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/**
 * 4단계의 동시성 실험. 끝내기 방법 셋(app.battle.finish-strategy)과 테스트에만 있는 순진한 방법 셋을 상황 여섯(S1~S6)에서
 * 여러 판 돌려, 틀린 판을 세고 시간, 잠금, 충돌, 누가 끝냈는지를 잰 뒤 표로 남긴다(api/build/reports/concurrency-lab/results.md,
 * 판마다의 값은 rounds.csv). 판은 완성 조건(BattleFinishRaceTest)과 같은 것({@link FinishRace})이다. 다른 점은 단언하지 않고
 * 센다는 것이다.
 *
 * <p>./gradlew build에는 들지 않는다. 몇 분 걸리고, 맞는지 확인하는 테스트가 아니라 재는 실험이라서다. 따로 부른다.
 * <pre>
 * ./gradlew :api:concurrencyLab                  # 칸(방법 × 상황)마다 21판
 * ./gradlew :api:concurrencyLab -Plab.rounds=60  # 칸마다 60판
 * </pre>
 * 태그(concurrency-lab)로 :api:test에서 빠지고, api/build.gradle의 concurrencyLab만 이 태그를 돌린다. 그 태스크가 판 수를
 * 시스템 속성 lab.rounds로 넘기므로, 속성이 없으면(예: IDE에서 바로 돌림) 건너뛴다.
 *
 * <p>재는 법:
 * <ul>
 *   <li>1초마다 도는 진짜 스케줄러는 멈춰 둔다. 판의 요청과 판 뒤의 확인 한 번만 대결을 바꾼다.</li>
 *   <li>판 번호마다 상황 여섯을 차례로 돌고, 상황마다 방법 여섯을 섞은 순서로 한 판씩 한다. 방법마다 판을 몰아서 돌리면 DB에
 *       쌓인 행 수나 JIT가 데워진 정도가 방법마다 달라질 수 있어서다.</li>
 *   <li>누가 끝냈는지는 종료 소식을 보낸 스레드로 가린다({@link FinishRace.FinishedBy}).</li>
 *   <li>칸마다 처음 lab.warmup판(기본 1판)은 데우기라서 세지 않는다(JIT, 연결 풀, InnoDB 버퍼).</li>
 *   <li>잠금과 데드락은 MySQL 전체의 수라서 판 앞뒤의 차이로 본다. 스케줄러가 멈춰 있으니 그사이 DB를 바꾸는 것은 판의
 *       요청뿐이다(아웃박스 릴레이가 0.5초마다 읽기는 한다).</li>
 * </ul>
 *
 * <p>세 방법 중 하나라도 틀린 판이 있으면 표를 남긴 뒤 실패한다. 순진한 방법이 틀린 판은 세기만 한다.
 */
@IntegrationTest
@Tag(ConcurrencyLab.TAG)
@EnabledIfSystemProperty(named = ConcurrencyLab.ROUNDS, matches = "[1-9][0-9]*")
class ConcurrencyLab {

    /** :api:test에서 빼고 :api:concurrencyLab에서만 돌리는 태그(api/build.gradle). */
    static final String TAG = "concurrency-lab";
    /** 칸(방법 × 상황)마다 셀 판 수. api/build.gradle이 -Plab.rounds(기본 21)를 넘긴다. */
    static final String ROUNDS = "lab.rounds";
    /** 세지 않고 먼저 돌려 데우는 판 수(칸마다). */
    static final String WARMUP = "lab.warmup";
    /** 결과를 쓰는 폴더. */
    static final String REPORT_DIR = "lab.reportDir";

    private static final Logger log = LoggerFactory.getLogger(ConcurrencyLab.class);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Autowired
    ApplicationContext context;

    @Autowired
    DataSource dataSource;

    @Autowired
    MySQLContainer mysql;

    @Autowired
    RabbitMQContainer rabbitMq;

    @Test
    void compareTheFinishStrategies() throws Exception {
        int rounds = Integer.parseInt(System.getProperty(ROUNDS));
        int warmup = Integer.parseInt(System.getProperty(WARMUP, "1"));
        Path reportDir = Path.of(System.getProperty(REPORT_DIR, "build/reports/concurrency-lab"));
        Map<Cell, Tally> tallies = new LinkedHashMap<>();
        for (Scenario scenario : Scenario.values()) {
            for (Variant variant : Variant.values()) {
                tallies.put(new Cell(scenario, variant), new Tally());
            }
        }
        List<String> csv = new ArrayList<>(List.of(RoundRecord.CSV_HEADER));
        ZonedDateTime startedAt = ZonedDateTime.now(SEOUL);
        long started = System.nanoTime();
        String stoppedBy = null;
        try (FinishRace race = new FinishRace(context)) {
            String environment = environment(race);
            try {
                for (int round = 0; round < warmup; round++) {
                    playRound(race, round, 7919, null); // 데우기는 세는 판과 다른 순서로 섞는다(씨앗만 다르다)
                }
                for (int round = 0; round < rounds; round++) {
                    playRound(race, round, 0, played -> {
                        tallies.get(new Cell(played.scenario(), played.variant())).add(played);
                        csv.add(played.csv());
                    });
                    log.info("Concurrency lab: round {}/{} done after {} s", round + 1, rounds,
                            TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started));
                }
            } catch (Exception | AssertionError e) {
                stoppedBy = e.toString();
                throw e;
            } finally {
                Duration took = Duration.ofNanos(System.nanoTime() - started);
                Path written = write(reportDir, tallies, csv, environment, startedAt, took, rounds, warmup, stoppedBy);
                log.info("Concurrency lab: wrote {}", written.toAbsolutePath());
            }
        }

        // 세 방법은 한 판도 틀리면 안 된다. 틀렸다면 표를 남긴 뒤 실패로 알린다.
        Map<Cell, Integer> wrong = new LinkedHashMap<>();
        tallies.forEach((cell, tally) -> {
            if (!cell.variant().naive() && tally.wrongRounds > 0) {
                wrong.put(cell, tally.wrongRounds);
            }
        });
        assertThat(wrong).as("wrong rounds of the production strategies; see %s", reportDir.resolve("results.md"))
                .isEmpty();
    }

    /**
     * 판 번호 하나를 돈다. 상황 여섯을 차례로, 상황마다 여섯 방법을 섞은 순서로 한 판씩 한다. record가 null이면 데우기다.
     */
    private void playRound(FinishRace race, int round, long seed, @Nullable Consumer<RoundRecord> record)
            throws Exception {
        for (Scenario scenario : Scenario.values()) {
            List<Variant> order = new ArrayList<>(List.of(Variant.values()));
            Collections.shuffle(order, new Random(seed + 31L * round + scenario.ordinal()));
            for (Variant variant : order) {
                race.use(variant);
                RoundRecord played = play(race, scenario, round);
                if (record != null) {
                    record.accept(played);
                }
            }
        }
    }

    private static RoundRecord play(FinishRace race, Scenario scenario, int round) throws Exception {
        if (scenario != Scenario.S5_SUBMIT_AT_THE_LAST_MOMENT) {
            return RoundRecord.of(race.variant(), scenario, round, race.run(race.prepare(scenario, round), round), null);
        }
        LastMoment lastMoment = race.raceAtTheLastMoment(round);
        Observation judged = race.finishAfterTheLastMoment(lastMoment);
        return RoundRecord.of(race.variant(), scenario, round, lastMoment.waiting(), judged);
    }

    // ---- 센 것 ----

    /** 표의 한 줄. */
    record Cell(Scenario scenario, Variant variant) {
    }

    /** 표 1의 열. 판에서 틀린 것({@link Violation})을 넷으로 묶는다. 요청의 예외와 BATTLE_BUSY는 틀린 끝이 아니라서 표 3에서 센다. */
    enum Anomaly {
        WRONG_OUTCOME("틀린 끝 상태", Violation.NOT_SERIAL, Violation.NOT_EXPECTED, Violation.MORE_THAN_ONE_FORFEIT,
                Violation.UNEXPECTED_FORFEIT_RESPONSE),
        PREMATURE_FINISH("이른 종료", Violation.PREMATURE_FINISH),
        DUPLICATE_EVENT("종료 소식 중복", Violation.DUPLICATE_FINISH_MESSAGE),
        EVENT_DIFFERS_FROM_DB("소식과 DB가 다름", Violation.NO_FINISH_MESSAGE, Violation.MESSAGE_DIFFERS_FROM_DB,
                Violation.MESSAGE_WHILE_RUNNING);

        final String title;
        final Set<Violation> violations;

        Anomaly(String title, Violation first, Violation... rest) {
            this.title = title;
            this.violations = EnumSet.of(first, rest);
        }

        static Set<Anomaly> of(Set<Violation> violations) {
            Set<Anomaly> anomalies = EnumSet.noneOf(Anomaly.class);
            for (Anomaly anomaly : values()) {
                if (violations.stream().anyMatch(anomaly.violations::contains)) {
                    anomalies.add(anomaly);
                }
            }
            return anomalies;
        }
    }

    /**
     * 판 하나에서 센 것과 잰 것.
     *
     * @param violations 틀린 것과 그 내용. S5는 결과가 오기 전과 온 뒤를 합친다
     * @param outcome    마지막 끝 상태. S5는 결과가 온 뒤다(첫 단계에서 이미 끝났으면 그때의 것)
     * @param race       한꺼번에 놓은 요청들이 한 일. S5는 첫 단계(확인 99개)다
     * @param finishedBy 대결을 끝낸 쪽. S5는 결과가 온 뒤의 것이다(첫 단계에서 이미 끝났으면 그때 끝낸 쪽)
     */
    record RoundRecord(Variant variant, Scenario scenario, int round, Map<Violation, String> violations, Outcome outcome,
            FinishRace.Race race, FinishedBy finishedBy) {

        static final String CSV_HEADER = "scenario,variant,round,case,violations,status,reason,winner,forfeited_by,"
                + "finished_by,wall_ms,request_p50_ms,request_p95_ms,request_max_ms,row_lock_waits,"
                + "row_lock_time_ms,deadlocks,optimistic_conflicts,optimistic_retries,optimistic_give_ups,"
                + "conditional_zero_row_claims,conditional_corrections,pool_acquires,pool_acquire_ms,failed_requests,"
                + "busy_forfeits";

        static RoundRecord of(Variant variant, Scenario scenario, int round, Observation raced,
                @Nullable Observation judged) {
            Map<Violation, String> violations = new EnumMap<>(Violation.class);
            violations.putAll(raced.violations());
            FinishedBy finishedBy;
            Outcome outcome;
            if (judged != null) {
                judged.violations().forEach((violation, detail) ->
                        violations.merge(violation, "(결과가 온 뒤) " + detail, (first, second) -> first + "\n" + second));
                outcome = judged.actual();
                finishedBy = judged.race().finishedBy();
            } else {
                outcome = raced.actual();
                finishedBy = raced.race().finishedBy();
            }
            return new RoundRecord(variant, scenario, round, violations, outcome, raced.race(), finishedBy);
        }

        Set<Anomaly> anomalies() {
            return Anomaly.of(violations.keySet());
        }

        long failedRequests() {
            return race.requests().stream().filter(timed -> timed.response().startsWith(FinishRace.FAILED)).count();
        }

        long busyForfeits() {
            return race.requests().stream()
                    .filter(timed -> timed.response().equals(FinishRace.REFUSED + ErrorCode.BATTLE_BUSY))
                    .count();
        }

        /** 끝 상태를 짧게(예: BOTH_SOLVED, FORFEIT, FINISHING). */
        String outcomeName() {
            return outcome.reason() != null ? outcome.reason().name() : outcome.status().name();
        }

        String csv() {
            List<Long> nanos = race.requests().stream().map(Timed::nanos).toList();
            Counters spent = race.spent();
            String winner = outcome.winnerUserId() == null ? "none" : String.valueOf(outcome.winnerUserId());
            return String.join(",", scenario.name(), variant.name(), String.valueOf(round),
                    String.valueOf(scenario.caseOf(round)),
                    violations.keySet().stream().map(Violation::name).collect(Collectors.joining("|")),
                    outcome.status().name(), String.valueOf(outcome.reason()), winner, String.valueOf(outcome.forfeitedBy()),
                    finishedBy.name(), millis(race.wallNanos()), millis(percentile(nanos, 0.50)),
                    millis(percentile(nanos, 0.95)), millis(percentile(nanos, 1.0)), String.valueOf(spent.rowLockWaits()),
                    String.valueOf(spent.rowLockTimeMillis()), String.valueOf(spent.deadlocks()),
                    String.valueOf(spent.stats().optimisticConflicts()), String.valueOf(spent.stats().optimisticRetries()),
                    String.valueOf(spent.stats().optimisticGiveUps()),
                    String.valueOf(spent.stats().conditionalZeroRowClaims()),
                    String.valueOf(spent.stats().conditionalCorrections()), String.valueOf(spent.poolAcquires()),
                    spent.poolAcquireNanos() < 0 ? "" : millis(spent.poolAcquireNanos()),
                    String.valueOf(failedRequests()), String.valueOf(busyForfeits()));
        }
    }

    /** 칸 하나(방법 × 상황)에 모은 것. */
    static final class Tally {
        int rounds;
        int wrongRounds;
        final Map<Anomaly, Integer> anomalies = new EnumMap<>(Anomaly.class);
        final Map<String, Integer> outcomes = new TreeMap<>();
        final List<Long> wallNanos = new ArrayList<>();
        final List<Long> requestNanos = new ArrayList<>();
        final Map<Kind, List<Long>> requestNanosByKind = new EnumMap<>(Kind.class);
        long rowLockWaits;
        long rowLockTimeMillis;
        long deadlocks;
        long optimisticConflicts;
        long optimisticRetries;
        long optimisticGiveUps;
        long conditionalZeroRowClaims;
        long conditionalCorrections;
        long poolAcquires;
        long poolAcquireNanos;
        boolean poolMeasured = true;
        final Map<FinishedBy, Integer> finishedBy = new EnumMap<>(FinishedBy.class);
        long failedRequests;
        long busyForfeits;
        /** 틀린 판의 예. 칸마다 처음 {@value #EXAMPLES}판만 둔다. */
        final List<String> examples = new ArrayList<>();

        static final int EXAMPLES = 2;

        void add(RoundRecord played) {
            rounds++;
            Set<Anomaly> found = played.anomalies();
            if (!found.isEmpty()) {
                wrongRounds++;
                if (examples.size() < EXAMPLES) {
                    examples.add(example(played));
                }
            }
            found.forEach(anomaly -> anomalies.merge(anomaly, 1, Integer::sum));
            outcomes.merge(played.outcomeName(), 1, Integer::sum);
            wallNanos.add(played.race().wallNanos());
            for (Timed timed : played.race().requests()) {
                requestNanos.add(timed.nanos());
                requestNanosByKind.computeIfAbsent(timed.kind(), kind -> new ArrayList<>()).add(timed.nanos());
            }
            Counters spent = played.race().spent();
            rowLockWaits += spent.rowLockWaits();
            rowLockTimeMillis += spent.rowLockTimeMillis();
            deadlocks += spent.deadlocks();
            optimisticConflicts += spent.stats().optimisticConflicts();
            optimisticRetries += spent.stats().optimisticRetries();
            optimisticGiveUps += spent.stats().optimisticGiveUps();
            conditionalZeroRowClaims += spent.stats().conditionalZeroRowClaims();
            conditionalCorrections += spent.stats().conditionalCorrections();
            if (spent.poolAcquires() < 0) {
                poolMeasured = false;
            } else {
                poolAcquires += spent.poolAcquires();
                poolAcquireNanos += spent.poolAcquireNanos();
            }
            finishedBy.merge(played.finishedBy(), 1, Integer::sum);
            failedRequests += played.failedRequests();
            busyForfeits += played.busyForfeits();
        }

        /** 확인(판 안이든 뒤든)이 끝낸 판 수. */
        int finishedByCheck() {
            return finishedBy.entrySet().stream()
                    .filter(entry -> entry.getKey().byCheck())
                    .mapToInt(Map.Entry::getValue)
                    .sum();
        }

        /** 끝낸 쪽이 by인 판 수. */
        int finishedBy(FinishedBy by) {
            return finishedBy.getOrDefault(by, 0);
        }

        /** 틀린 판 하나를 사람이 읽을 모양으로. 내용이 길면(정답지의 끝 상태들) 자른다. */
        private static String example(RoundRecord played) {
            StringBuilder text = new StringBuilder(
                    "판 " + played.round() + " (경우 " + played.scenario().caseOf(played.round()) + ")");
            played.violations().forEach((violation, detail) -> text.append("\n").append(violation).append(": ")
                    .append(detail.length() > 1500 ? detail.substring(0, 1500) + " …" : detail));
            return text.toString();
        }

        /** 판당 평균. */
        String perRound(long total) {
            return rounds == 0 ? "-" : String.format(Locale.ROOT, "%.1f", (double) total / rounds);
        }
    }

    // ---- 표 ----

    private static Path write(Path reportDir, Map<Cell, Tally> tallies, List<String> csv, String environment,
            ZonedDateTime startedAt, Duration took, int rounds, int warmup, @Nullable String stoppedBy) throws IOException {
        Files.createDirectories(reportDir);
        Files.write(reportDir.resolve("rounds.csv"), csv, UTF_8);
        StringBuilder md = new StringBuilder();
        md.append("# 대결 끝내기 동시성 실험 결과\n\n");
        md.append("`./gradlew :api:concurrencyLab -Plab.rounds=").append(rounds).append("`로 만든 표다(api 테스트의 ")
                .append("`ConcurrencyLab`). 판마다의 값은 같은 폴더의 `rounds.csv`에 있다.\n\n");
        md.append("- 언제: ").append(startedAt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))).append(" (KST), ")
                .append("걸린 시간 ").append(took.toMinutes()).append("분 ").append(took.toSecondsPart()).append("초\n");
        md.append("- 판: 칸(방법 × 상황)마다 ").append(rounds).append("판. 그 앞에 칸마다 ").append(warmup)
                .append("판은 데우기라서 세지 않았다. 판마다 요청 100개를 장벽 하나로 한꺼번에 놓는다(S5는 열어 둔 제출 하나와 ")
                .append("확인 99개, S6은 채점 결과 둘).\n");
        md.append("- 순서: 판 번호마다 상황 S1~S6을 차례로 돌고, 상황마다 방법 여섯을 섞은 순서로 한 판씩 했다.\n");
        md.append("- 1초마다 도는 스케줄러는 멈춰 두었다. 판이 끝나면 확인을 한 번 더 한다(1초 뒤의 스케줄러를 대신한다).\n");
        if (stoppedBy != null) {
            md.append("- **실험이 중간에 멈췄다**: ").append(stoppedBy).append(". 아래 표는 그때까지 센 판만 담았다.\n");
        }
        md.append('\n').append(environment).append('\n');

        md.append("## 표 1. 맞았나\n\n");
        md.append("틀린 판은 아래 넷 중 하나라도 있는 판이다. 한 판에 여럿이 있을 수 있다.\n\n");
        md.append("| 상황 | 방법 | 판 | 틀린 판 |");
        for (Anomaly anomaly : Anomaly.values()) {
            md.append(' ').append(anomaly.title).append(" |");
        }
        md.append(" 끝(판 수) |\n|---|---|--:|--:|");
        md.append("--:|".repeat(Anomaly.values().length)).append("---|\n");
        tallies.forEach((cell, tally) -> {
            md.append("| ").append(scenarioName(cell.scenario())).append(" | ").append(cell.variant()).append(" | ")
                    .append(tally.rounds).append(" | ").append(tally.wrongRounds).append(" |");
            for (Anomaly anomaly : Anomaly.values()) {
                md.append(' ').append(tally.anomalies.getOrDefault(anomaly, 0)).append(" |");
            }
            md.append(' ').append(tally.outcomes.entrySet().stream()
                    .map(entry -> entry.getKey() + " " + entry.getValue())
                    .collect(Collectors.joining(", "))).append(" |\n");
        });

        md.append("\n## 표 2. 얼마나 걸렸나 (ms)\n\n");
        md.append("| 상황 | 방법 | 판 p50 | 판 p95 | 요청 p50 | 요청 p95 | 요청 최대 | 연결 대기(요청당 평균) | 확인이 끝낸 판 |\n");
        md.append("|---|---|--:|--:|--:|--:|--:|--:|--:|\n");
        tallies.forEach((cell, tally) -> md.append("| ").append(scenarioName(cell.scenario())).append(" | ")
                .append(cell.variant()).append(" | ")
                .append(millis(percentile(tally.wallNanos, 0.50))).append(" | ")
                .append(millis(percentile(tally.wallNanos, 0.95))).append(" | ")
                .append(millis(percentile(tally.requestNanos, 0.50))).append(" | ")
                .append(millis(percentile(tally.requestNanos, 0.95))).append(" | ")
                .append(millis(percentile(tally.requestNanos, 1.0))).append(" | ")
                .append(!tally.poolMeasured || tally.poolAcquires == 0 ? "-" : String.format(Locale.ROOT, "%.1f",
                        tally.poolAcquireNanos / 1e6 / tally.poolAcquires)).append(" | ")
                .append(tally.finishedByCheck()).append(" |\n"));

        md.append("\n## 표 3. 무엇을 기다리고 무엇과 부딪혔나\n\n");
        md.append("판당 평균이다. 데드락, 그만둠, 요청 예외, BATTLE_BUSY는 모든 판의 합이다.\n\n");
        md.append("| 상황 | 방법 | 행 잠금 대기 | 행 잠금 시간(ms) | 데드락 | 낙관 충돌 | 낙관 다시 시도 | 낙관 그만둠 | ")
                .append("조건부 0행 | 조건부 고침 | 요청 예외 | BATTLE_BUSY |\n");
        md.append("|---|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|--:|\n");
        tallies.forEach((cell, tally) -> md.append("| ").append(scenarioName(cell.scenario())).append(" | ")
                .append(cell.variant()).append(" | ")
                .append(tally.perRound(tally.rowLockWaits)).append(" | ")
                .append(tally.perRound(tally.rowLockTimeMillis)).append(" | ")
                .append(tally.deadlocks).append(" | ")
                .append(tally.perRound(tally.optimisticConflicts)).append(" | ")
                .append(tally.perRound(tally.optimisticRetries)).append(" | ")
                .append(tally.optimisticGiveUps).append(" | ")
                .append(tally.perRound(tally.conditionalZeroRowClaims)).append(" | ")
                .append(tally.perRound(tally.conditionalCorrections)).append(" | ")
                .append(tally.failedRequests).append(" | ")
                .append(tally.busyForfeits).append(" |\n"));

        md.append("\n## 표 4. 요청 종류마다 걸린 시간 (ms, p50 / p95)\n\n");
        md.append("| 상황 | 방법 | 확인 | 채점 결과 | 기권 |\n|---|---|--:|--:|--:|\n");
        tallies.forEach((cell, tally) -> {
            md.append("| ").append(scenarioName(cell.scenario())).append(" | ").append(cell.variant()).append(" |");
            for (Kind kind : Kind.values()) {
                List<Long> nanos = tally.requestNanosByKind.getOrDefault(kind, List.of());
                md.append(' ').append(nanos.isEmpty() ? "-"
                        : millis(percentile(nanos, 0.50)) + " / " + millis(percentile(nanos, 0.95))).append(" |");
            }
            md.append('\n');
        });

        md.append("\n## 표 5. 누가 끝냈나 (판 수)\n\n");
        md.append("종료 소식(BATTLE_FINISHED)을 보낸 쪽이다. 판 안의 확인과 판 뒤의 확인을 더하면 표 2의 \"확인이 끝낸 판\"이다.\n\n");
        md.append("| 상황 | 방법 | 채점 결과 | 기권 | 판 안의 확인 | 판 뒤의 확인 | 그 밖 |\n|---|---|--:|--:|--:|--:|--:|\n");
        tallies.forEach((cell, tally) -> md.append("| ").append(scenarioName(cell.scenario())).append(" | ")
                .append(cell.variant()).append(" | ")
                .append(tally.finishedBy(FinishedBy.RESULT)).append(" | ")
                .append(tally.finishedBy(FinishedBy.FORFEIT)).append(" | ")
                .append(tally.finishedBy(FinishedBy.CHECK_IN_RACE)).append(" | ")
                .append(tally.finishedBy(FinishedBy.CHECK_AFTER_RACE)).append(" | ")
                .append(tally.finishedBy(FinishedBy.NONE) + tally.finishedBy(FinishedBy.OTHER)).append(" |\n"));

        md.append("\n## 틀린 판의 예\n\n");
        md.append("칸마다 처음 ").append(Tally.EXAMPLES).append("판까지. 내용은 `FinishRace.Observation#violations`가 남긴 그대로다")
                .append("(Outcome은 상태, 이유, 승자, 받아들여진 기권, 제출, 두 사람의 성적 순서다).\n");
        boolean anyWrong = false;
        for (Map.Entry<Cell, Tally> entry : tallies.entrySet()) {
            if (entry.getValue().examples.isEmpty()) {
                continue;
            }
            anyWrong = true;
            md.append("\n### ").append(scenarioName(entry.getKey().scenario())).append(", ").append(entry.getKey().variant())
                    .append(" (").append(entry.getValue().wrongRounds).append("/").append(entry.getValue().rounds).append("판)\n");
            for (String example : entry.getValue().examples) {
                md.append("\n```\n").append(example).append("\n```\n");
            }
        }
        if (!anyWrong) {
            md.append("\n틀린 판이 없었다.\n");
        }

        md.append("""

                ## 읽는 법

                - 상황: S1 동시 정답, S2 정답과 시간 종료 겹침, S3 FINISHING 처리, S4 혼합(두 사람의 기권, 정답, 확인), S5 마감 \
                직전 제출, S6 결과 둘이 겹침(확인도 기권도 없이 채점 결과 둘만). 자세한 것은 `FinishRace`의 설명에 있다. 경우는 \
                판 번호를 3으로 나눈 나머지로 고른다. S1~S3과 S6은 세 가지 경우를 돌아가며 쓴다. S4와 S5는 두 가지 경우인데, \
                나머지가 1인 판만 두 번째 경우라서 첫 경우가 두 배로 돈다(rounds.csv의 case 열).
                - 방법: PESSIMISTIC, CONDITIONAL, OPTIMISTIC은 운영 코드의 방법이다. 아래 셋은 테스트에만 있다. NAIVE_CONDITIONAL은 \
                확인 단계를 뺀 조건부 UPDATE, NAIVE_OPTIMISTIC은 제출이 version을 올리지 않는 낙관적 락, NAIVE_RESULT는 채점 결과가 \
                바꿀 것이 없다고 보면 대결 행을 잡지 않는 조건부 UPDATE다(처음 구현의 CONDITIONAL이 이랬다). NAIVE_OPTIMISTIC은 \
                제출만 다르므로 판 안에 제출이 없는 S1~S4와 S6에서는 OPTIMISTIC과 같은 코드다. NAIVE_RESULT는 결과가 "바꿀 것이 \
                없다"고 볼 수 있는 판(S3의 case 2인 CE와 WA, S6)에서만 CONDITIONAL과 다르게 돈다. 같은 코드인 두 줄의 차이는 재는 \
                데서 생기는 흔들림이다.
                - 틀린 끝 상태: 끝 상태(상태, 이유, 승자, 받아들여진 기권, 제출과 판정, 두 사람의 성적)가 같은 일을 어떤 순서로 \
                하나씩 해도 나오지 않는 것이거나, 상황이 바란 끝과 다르거나, 기권이 둘 이상 받아들여졌다.
                - 이른 종료: 시간 안에 받은 제출이 채점 중인데 시간 종료(TIME_UP)나 따라잡을 수 없음으로 끝났다.
                - 종료 소식 중복: BATTLE_FINISHED가 두 번 이상 나갔다. 소식과 DB가 다름: 끝났는데 소식이 없거나, 끝나지 않았는데 \
                소식이 나갔거나, 소식의 이유·승자·성적이 DB와 다르다.
                - 끝(판 수): 마지막 끝 상태별 판 수. S5는 결과가 온 뒤다.
                - 판 시간: 장벽이 열린 때부터 마지막 요청이 끝날 때까지. S5는 열어 둔 제출이 커밋될 때까지가 들어 있다(실험이 \
                확인 하나가 대결 행을 기다리기 시작한 것을 보고 커밋한다).
                - 요청 시간: 장벽을 지난 뒤 그 요청이 끝날 때까지. 연결 풀(최대 10개)에서 기다린 시간과 잠금을 기다린 시간이 \
                들어 있다. 연결 대기는 Hikari가 연결을 빌려주기까지 기다린 시간(Micrometer의 hikaricp.connections.acquire)의 \
                요청당 평균이다.
                - 확인이 끝낸 판: 판 안의 확인이나 판 뒤의 확인이 끝낸 판(표 5). 판 동안 시계가 멈춰 있어서 끝낼 때는 채점 결과나 \
                기권이 만든다. 그러니 확인이 끝냈다면 그 결과가 끝낼 때를 놓친 것이다. 실제로는 최대 1초 뒤에 스케줄러가 끝낸다. \
                예외는 S5의 NAIVE_CONDITIONAL과 NAIVE_OPTIMISTIC이다. 그 칸은 확인이 시간 안에 받은 제출을 무시하고 이르게 끝낸 \
                것이다(표 1의 이른 종료).
                - 누가 끝냈나(표 5): 종료 소식을 보낸 스레드로 가린다. 판의 요청은 종류의 이름을 붙인 스레드에서, 판 뒤의 확인은 \
                따로 이름을 붙인 스레드에서 돈다. S5는 결과가 온 뒤의 것이다. 그 결과는 RabbitMQ의 리스너가 반영하므로 DB로 \
                가린다(결과가 보일 때 이미 끝났으면 그 결과가 끝냈다). 기권 칸에는 낙관적 락의 기권이 규칙이 이미 정한 끝내기를 \
                쓰고 BATTLE_OVER로 답한 판도 든다(이유는 표 1의 끝). 그 밖은 끝나지 않았거나 판의 것이 아닌 스레드가 보낸 판이고 \
                0이어야 한다.
                - 행 잠금 대기, 행 잠금 시간: SHOW GLOBAL STATUS의 Innodb_row_lock_waits, Innodb_row_lock_time을 판 앞뒤로 읽어 \
                뺀 값. 데드락은 information_schema.INNODB_METRICS의 lock_deadlocks다. MySQL 전체의 값이지만 스케줄러를 멈춰 \
                두었으므로 판의 요청이 거의 전부다.
                - 낙관 충돌·다시 시도·그만둠, 조건부 0행·고침: 끝내기 방법이 센 값(FinishStats). 요청 예외는 예외로 끝난 요청 \
                수, BATTLE_BUSY는 낙관적 락이 시도를 다 써서 409로 답한 기권 수다.
                """);
        Path report = reportDir.resolve("results.md");
        Files.writeString(report, md.toString(), UTF_8);
        return report;
    }

    private static String scenarioName(Scenario scenario) {
        return switch (scenario) {
            case S1_BOTH_SOLVE_AT_ONCE -> "S1 동시 정답";
            case S2_SOLVE_AT_TIME_UP -> "S2 정답과 시간 종료";
            case S3_FINISHING -> "S3 FINISHING";
            case S4_MIXED -> "S4 혼합";
            case S5_SUBMIT_AT_THE_LAST_MOMENT -> "S5 마감 직전 제출";
            case S6_TWO_RESULTS_AT_ONCE -> "S6 결과 둘이 겹침";
        };
    }

    /** 가장 가까운 순위로 고른 분위수(q가 1이면 최대값). 값이 없으면 -1이다. */
    static long percentile(List<Long> values, double q) {
        if (values.isEmpty()) {
            return -1;
        }
        long[] sorted = values.stream().mapToLong(Long::longValue).sorted().toArray();
        int rank = (int) Math.ceil(q * sorted.length);
        return sorted[Math.min(Math.max(rank, 1), sorted.length) - 1];
    }

    static String millis(long nanos) {
        return nanos < 0 ? "-" : String.format(Locale.ROOT, "%.1f", nanos / 1e6);
    }

    // ---- 환경 ----

    /** 실험한 환경을 표로 적는다. 결과는 이 컴퓨터와 이 설정에서의 값이다. */
    private String environment(FinishRace race) throws Exception {
        Map<String, String> rows = new LinkedHashMap<>();
        com.sun.management.OperatingSystemMXBean os =
                (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        rows.put("컴퓨터", cpuName() + ", 코어 " + Runtime.getRuntime().availableProcessors() + "개, 메모리 "
                + gibibytes(os.getTotalMemorySize()) + ", " + System.getProperty("os.name") + " "
                + System.getProperty("os.version") + " (" + System.getProperty("os.arch") + ")");
        rows.put("JVM", System.getProperty("java.vm.name") + " " + System.getProperty("java.runtime.version")
                + ", 최대 힙 " + gibibytes(Runtime.getRuntime().maxMemory()));
        Info docker = DockerClientFactory.instance().getInfo();
        rows.put("Docker", docker.getOperatingSystem() + " " + docker.getServerVersion() + ", CPU " + docker.getNCPU()
                + "개, 메모리 " + (docker.getMemTotal() == null ? "?" : gibibytes(docker.getMemTotal())));
        rows.put("Testcontainers", versionOf(DockerClientFactory.class));
        rows.put("MySQL", race.observer().queryForObject("SELECT VERSION()", String.class) + " (이미지 "
                + mysql.getDockerImageName() + "), 기본 격리 수준 "
                + race.observer().queryForObject("SELECT @@global.transaction_isolation", String.class)
                + "(대결을 바꾸는 트랜잭션은 READ COMMITTED), innodb_lock_wait_timeout "
                + race.observer().queryForObject("SELECT @@global.innodb_lock_wait_timeout", String.class) + "초");
        rows.put("RabbitMQ", "이미지 " + rabbitMq.getDockerImageName());
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
        rows.put("연결 풀", "HikariCP " + versionOf(HikariDataSource.class) + ", 최대 " + pool.getMaximumPoolSize()
                + "개, 연결 기다림 상한 " + pool.getConnectionTimeout() + " ms"
                + (race.measuresPoolWaits() ? "" : " (연결 대기는 잴 수 없었다)"));
        rows.put("Spring Boot", SpringBootVersion.getVersion());
        return "## 환경\n\n| 항목 | 값 |\n|---|---|\n" + rows.entrySet().stream()
                .map(row -> "| " + row.getKey() + " | " + row.getValue() + " |")
                .collect(Collectors.joining("\n")) + "\n";
    }

    private static String gibibytes(long bytes) {
        return String.format(Locale.ROOT, "%.1f GiB", bytes / (1024.0 * 1024 * 1024));
    }

    /** 클래스가 든 jar의 버전. 매니페스트에 없으면 jar 파일 이름에서 읽는다. */
    private static String versionOf(Class<?> type) {
        String version = type.getPackage().getImplementationVersion();
        if (version != null) {
            return version;
        }
        String jar = Path.of(type.getProtectionDomain().getCodeSource().getLocation().getPath()).getFileName().toString();
        return jar.replaceFirst("^.*?-(\\d[^/]*)\\.jar$", "$1");
    }

    /** CPU 이름. macOS는 sysctl, 리눅스는 /proc/cpuinfo에서 읽는다. 못 읽으면 물음표다. */
    private static String cpuName() {
        try {
            if (System.getProperty("os.name", "").startsWith("Mac")) {
                Process process = new ProcessBuilder("sysctl", "-n", "machdep.cpu.brand_string")
                        .redirectErrorStream(true).start();
                String name = new String(process.getInputStream().readAllBytes(), UTF_8).trim();
                return process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0 ? name : "?";
            }
            Path cpuinfo = Path.of("/proc/cpuinfo");
            if (Files.isReadable(cpuinfo)) {
                return Files.readAllLines(cpuinfo).stream()
                        .filter(line -> line.startsWith("model name"))
                        .findFirst()
                        .map(line -> line.substring(line.indexOf(':') + 1).trim())
                        .orElse("?");
            }
        } catch (IOException e) {
            log.debug("Could not read the CPU name", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return "?";
    }
}
