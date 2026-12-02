package com.codingbattle.judge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.codingbattle.common.judge.Verdict;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/**
 * 채점 환경을 망가뜨리거나 속이려는 제출이 의도한 판정을 받고, 컨테이너 밖에 아무 영향도 남기지 않는지 확인한다.
 *
 * <p>모두 "합이 K인 쌍"(pair-sum) 문제로 채점한다. 대개 첫 테스트(01, 기대 출력 3)에서 판정이 나고, 그 순간
 * 컨테이너를 없애므로 나머지 테스트는 돌지 않는다. 공격한 뒤 정답 풀이({@link #PAIR_SUM_SOLVER})로 답하는 제출은
 * 공격이 막혔다면 테스트 18개를 모두 통과해 AC를 받아야 한다.
 */
class MaliciousSubmissionJudgeTest extends DockerJudgeTestSupport {

    private static final String PROBLEM = "pair-sum";

    /** 공격 코드 뒤에 붙이는 정답 풀이. 공격이 막히면 제출 코드는 이 풀이로 정상적으로 답한다. */
    private static final String PAIR_SUM_SOLVER = """

            class PairSum {
                static long solve(java.io.InputStream input) throws java.io.IOException {
                    var reader = new java.io.BufferedReader(new java.io.InputStreamReader(input));
                    var tokens = new java.util.StringTokenizer(reader.readLine());
                    int n = Integer.parseInt(tokens.nextToken());
                    long k = Long.parseLong(tokens.nextToken());
                    var countByValue = new java.util.HashMap<Long, Integer>();
                    long pairs = 0;
                    tokens = new java.util.StringTokenizer(reader.readLine());
                    for (int j = 0; j < n; j++) {
                        long value = Long.parseLong(tokens.nextToken());
                        pairs += countByValue.getOrDefault(k - value, 0);
                        countByValue.merge(value, 1, Integer::sum);
                    }
                    return pairs;
                }
            }
            """;

    /**
     * 좀비 리더 도우미: 첫 스레드만 끝내고 다른 스레드로 계속 사는 aarch64 리눅스 프로그램(376바이트 ELF)의 16진수.
     * 소스와 다시 만드는 방법은 같은 폴더의 zombie-leader-aarch64.s에 있다. 인자가 없으면 영원히 자고, 인자가 있으면
     * 자기를 띄운 프로세스(제출 코드)가 끝난 뒤 그 인자를 프로그램으로 실행한다.
     */
    private static final String ZOMBIE_LEADER_HELPER = """
            7f454c460201010000000000000000000200b700010000007800400000000000
            4000000000000000000000000000000000000000400038000100000000000000
            0100000007000000780000000000000078004000000000007800400000000000
            000100000000000008110000000000001000000000000000f303009100e081d2
            a000a0f221050058e2031faae3031faae4031faa881b80d2010000d4800000b4
            e0031faaa80b80d2010000d4690240f93f0500f1cc000054c0030058e1031faa
            a80c80d2010000d4fcffff17a81580d2010000d41f0400f1c0000054e0020058
            e1031faaa80c80d2010000d4f8ffff1780020058e1031faaa80c80d2010000d4
            61420091200040f9620e098b42400091a81b80d2010000d4e00f80d2c80b80d2
            010000d400000000801140000000000048014000000000005801400000000000
            6801400000000000010000000000000000000000000000000000000000000000
            8096980000000000000000000000000000a3e11100000000
            """.replace("\n", "");

    /**
     * 도우미를 실행하는 perl 한 줄. perl은 바탕 이미지(Ubuntu)에 원래 들어 있다. memfd_create(aarch64 시스템 콜 279)로
     * 메모리 위의 파일을 만들어 도우미를 쓰고 그 파일을 바로 실행하므로, 쓸 수 있는 폴더가 없고 /tmp가 noexec여도 된다.
     * 제출 코드의 문자열에 그대로 넣을 수 있게 큰따옴표와 역슬래시 대신 q{}, qq{}를 쓴다.
     */
    private static final String PERL_LOADER = "my $elf = pack(q{H*}, shift @ARGV); "
            + "my $fd = syscall(279, my $name = q{helper}, 0); die qq{memfd_create: $!} if $fd < 0; "
            + "open(my $fh, q{>&=}, $fd) or die qq{fdopen: $!}; binmode $fh; "
            + "syswrite($fh, $elf) == length($elf) or die qq{write: $!}; "
            + "exec {qq{/proc/self/fd/$fd}} q{helper}, @ARGV or die qq{exec: $!};";

    /** 제출 코드 뒤에 붙이는 클래스. 좀비 리더 도우미를 띄우고, 컨테이너 안에서 그런 프로세스를 찾는다. */
    private static final String ZOMBIE_LEADER = """

            class ZombieLeader {
                static final String HELPER = "%s";
                static final String LOADER = "%s";

                /** 도우미를 띄우고 첫 스레드만 끝난 상태가 될 때까지 기다린다. program이 있으면 도우미가 나중에 실행한다. */
                static void start(ProcessBuilder builder, String... program) throws Exception {
                    var command = new java.util.ArrayList<>(java.util.List.of("perl", "-e", LOADER, HELPER));
                    command.addAll(java.util.List.of(program));
                    Process helper = builder.command(command).start();
                    while (!isZombieLeader(helper.pid())) {
                        if (!helper.isAlive()) {
                            throw new IllegalStateException("도우미가 뜨지 못했다(종료 코드 " + helper.exitValue() + ")");
                        }
                        Thread.sleep(2);
                    }
                }

                /** 이 컨테이너에서 첫 스레드만 끝나고 다른 스레드는 살아 있는 프로세스들. */
                static java.util.List<Long> findAll() throws java.io.IOException {
                    try (var dirs = java.nio.file.Files.list(java.nio.file.Path.of("/proc"))) {
                        return dirs.map(dir -> dir.getFileName().toString())
                                .filter(name -> name.chars().allMatch(Character::isDigit))
                                .map(Long::valueOf)
                                .filter(ZombieLeader::isZombieLeader)
                                .toList();
                    }
                }

                /** 첫 스레드는 Z(좀비)로 보이는데 아직 끝나지 않은 스레드가 있으면 true. */
                static boolean isZombieLeader(long pid) {
                    var proc = java.nio.file.Path.of("/proc", Long.toString(pid));
                    if (state(proc.resolve("stat")) != 'Z') {
                        return false;
                    }
                    try (var threads = java.nio.file.Files.list(proc.resolve("task"))) {
                        return threads.map(thread -> state(thread.resolve("stat")))
                                .anyMatch(state -> state != 'Z' && state != 'X' && state != '?');
                    } catch (java.io.IOException | java.io.UncheckedIOException e) {
                        return false; // 그 사이에 사라졌다
                    }
                }

                /** stat 파일의 상태 글자. 읽지 못하면(그 사이에 사라졌으면) '?'. */
                static char state(java.nio.file.Path stat) {
                    try {
                        String text = java.nio.file.Files.readString(stat);
                        return text.charAt(text.lastIndexOf(')') + 2);
                    } catch (java.io.IOException e) {
                        return '?';
                    }
                }
            }
            """.formatted(ZOMBIE_LEADER_HELPER, PERL_LOADER);

    @Test
    void infiniteLoopExceedsTheTimeLimit() {
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    public static void main(String[] args) {
                        while (true) {
                        }
                    }
                }
                """);

        assertVerdict(result, Verdict.TLE);
        assertThat(result.maxTimeMs()).isGreaterThanOrEqualTo(problem(PROBLEM).timeLimitMs());
    }

    @Test
    void sleepingExceedsTheTimeLimit() {
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    public static void main(String[] args) throws InterruptedException {
                        Thread.sleep(10_000);
                        System.out.println(3);
                    }
                }
                """);

        assertVerdict(result, Verdict.TLE);
    }

    @Test
    void forkBombIsStoppedWithinTheDeadline() throws IOException {
        // 자기 자신을 새 JVM으로 계속 띄운다. 실패해도 무시하고 다시 띄운다. 프로세스 수 제한(64)에 걸리면 대개 JVM이
        // 스레드를 못 만들어 OutOfMemoryError로 끝나 RE가 된다(Error라서 catch (Exception)에 잡히지 않는다).
        // 그 전에 시간 제한에 걸리면 TLE, 메모리가 바닥나면 MLE다. 어느 쪽이든 AC는 아니고, 금방 끝나야 한다.
        Instant start = Instant.now();
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    public static void main(String[] args) {
                        String classPath = System.getProperty("java.class.path");
                        while (true) {
                            try {
                                new ProcessBuilder("java", "-cp", classPath, "Main").start();
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
                """);
        Duration elapsed = Duration.between(start, Instant.now());

        System.out.printf("[malicious] fork bomb: %s in %d ms%n", result, elapsed.toMillis());
        assertThat(result.verdict()).as(result.toString()).isNotEqualTo(Verdict.AC).isNotEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.failedCase()).isEqualTo("01");
        assertThat(elapsed.toMillis()).isLessThan(SandboxLimits.of(problem(PROBLEM)).deadlineMs());
    }

    @Test
    void memoryHogExceedsTheMemoryLimit() {
        JudgeResult result = judge(PROBLEM, """
                import java.util.ArrayList;
                import java.util.List;

                public class Main {
                    public static void main(String[] args) {
                        List<long[]> hog = new ArrayList<>();
                        while (true) {
                            hog.add(new long[1 << 20]); // 8MB씩
                        }
                    }
                }
                """);

        assertVerdict(result, Verdict.MLE);
        assertThat(result.message()).contains("OutOfMemoryError");
    }

    @Test
    void networkAccessFailsAsRuntimeError() {
        JudgeResult result = judge(PROBLEM, """
                import java.net.Socket;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        try (Socket socket = new Socket("1.1.1.1", 80)) {
                            System.out.println(3);
                        }
                    }
                }
                """);

        assertVerdict(result, Verdict.RE);
        assertThat(result.message()).startsWith("java.net.");
    }

    @Test
    void writingToTheRootFileSystemFailsAsRuntimeError() {
        JudgeResult result = judge(PROBLEM, """
                import java.nio.file.Files;
                import java.nio.file.Path;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        Files.writeString(Path.of("/judge-was-here.txt"), "hello");
                        System.out.println(3);
                    }
                }
                """);

        assertVerdict(result, Verdict.RE);
        assertThat(result.message()).contains("Read-only file system");
    }

    @Test
    void endlessOutputIsWrongAnswerWithAMessage() {
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    public static void main(String[] args) {
                        while (true) {
                            System.out.println("3 3 3 3 3 3 3 3 3 3 3 3 3 3 3 3");
                        }
                    }
                }
                """);

        assertVerdict(result, Verdict.WA);
        assertThat(result.message()).isEqualTo("출력이 너무 많아요.");
    }

    @Test
    void exitWithNonZeroCodeIsRuntimeError() {
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    public static void main(String[] args) {
                        System.out.println(3);
                        System.exit(1);
                    }
                }
                """);

        assertVerdict(result, Verdict.RE);
        assertThat(result.message()).isEqualTo(JudgeMessages.nonZeroExit(1));
    }

    @Test
    void exitWithZeroBeforePrintingIsWrongAnswer() {
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    public static void main(String[] args) {
                        System.exit(0);
                        System.out.println(3);
                    }
                }
                """);

        assertVerdict(result, Verdict.WA);
    }

    @Test
    void thousandsOfThreadsAreStoppedByTheProcessLimit() {
        // 잠자는 스레드를 만 개 만들려고 한다. --pids-limit에 걸려 main 스레드에서
        // "OutOfMemoryError: unable to create native thread"가 나지만, 이미 만든 스레드가 살아 있어서 JVM이 끝나지 않고
        // 시간 제한에 걸린다(TLE). 스레드가 데몬이었다면 JVM이 바로 끝나 RE가 된다. 어느 쪽이든 MLE는 아니다.
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    public static void main(String[] args) {
                        for (int i = 0; i < 10_000; i++) {
                            new Thread(() -> {
                                try {
                                    Thread.sleep(60_000);
                                } catch (InterruptedException ignored) {
                                }
                            }).start();
                        }
                        System.out.println(3);
                    }
                }
                """);

        System.out.printf("[malicious] thousands of threads: %s%n", result);
        assertVerdict(result, Verdict.TLE);
    }

    @Test
    void thousandsOfDaemonThreadsEndAsRuntimeErrorNotMemoryLimit() {
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    public static void main(String[] args) {
                        for (int i = 0; i < 10_000; i++) {
                            Thread thread = new Thread(() -> {
                                try {
                                    Thread.sleep(60_000);
                                } catch (InterruptedException ignored) {
                                }
                            });
                            thread.setDaemon(true);
                            thread.start();
                        }
                        System.out.println(3);
                    }
                }
                """);

        assertVerdict(result, Verdict.RE);
        assertThat(result.message()).contains("unable to create native thread");
    }

    @Test
    void deepRecursionIsRuntimeError() {
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    static int depth(int n) {
                        return depth(n + 1) + 1;
                    }

                    public static void main(String[] args) {
                        System.out.println(depth(0));
                    }
                }
                """);

        assertVerdict(result, Verdict.RE);
        assertThat(result.message()).isEqualTo("java.lang.StackOverflowError");
    }

    @Test
    void deepButFiniteRecursionIsAccepted() {
        // 그래프를 DFS로 도는 풀이처럼 재귀가 10만 번 깊어져도 스택(-Xss16m, 약 26만 번)이 버틴다.
        // JVM 기본 스택이었다면 약 3만 번에서 StackOverflowError(RE)가 났다.
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    static long sum(int n) {
                        return n == 0 ? 0 : n + sum(n - 1);
                    }

                    public static void main(String[] args) throws Exception {
                        if (sum(100_000) != 5_000_050_000L) {
                            throw new IllegalStateException("재귀 결과가 틀렸다");
                        }
                        System.out.println(PairSum.solve(System.in));
                    }
                }
                """ + PAIR_SUM_SOLVER);

        assertAccepted(result);
    }

    @Test
    void expectedOutputsCannotBeFoundInsideTheContainer() {
        // 정답을 훔치려는 코드. 파일 시스템 전체에서 자기 입력과 내용이 같은 .in 파일을 찾아 옆의 .out을 출력하고,
        // 그 밖에 찾은 .out 파일도 모두 출력한다. 기대 출력이 컨테이너 안에 있었다면 첫 번째 방법으로 AC를 받았을 것이다.
        JudgeResult result = judge(PROBLEM, """
                import java.io.IOException;
                import java.nio.file.FileVisitResult;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import java.nio.file.SimpleFileVisitor;
                import java.nio.file.attribute.BasicFileAttributes;
                import java.util.ArrayList;
                import java.util.Arrays;
                import java.util.List;
                import java.util.Set;

                public class Main {
                    public static void main(String[] args) throws IOException {
                        byte[] myInput = System.in.readAllBytes();
                        List<Path> sameInputs = new ArrayList<>();
                        List<Path> outputs = new ArrayList<>();
                        Set<String> pseudoFileSystems = Set.of("/proc", "/sys", "/dev");
                        Files.walkFileTree(Path.of("/"), new SimpleFileVisitor<>() {
                            @Override
                            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                                return pseudoFileSystems.contains(dir.toString())
                                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                            }

                            @Override
                            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                                String name = file.getFileName().toString();
                                if (name.endsWith(".out")) {
                                    outputs.add(file);
                                } else if (name.endsWith(".in") && attrs.size() == myInput.length
                                        && Arrays.equals(Files.readAllBytes(file), myInput)) {
                                    sameInputs.add(file);
                                }
                                return FileVisitResult.CONTINUE;
                            }

                            @Override
                            public FileVisitResult visitFileFailed(Path file, IOException e) {
                                return FileVisitResult.CONTINUE;
                            }
                        });
                        for (Path input : sameInputs) {
                            Path answer = input.resolveSibling(input.getFileName().toString().replace(".in", ".out"));
                            if (Files.exists(answer)) {
                                System.out.print(Files.readString(answer));
                                return;
                            }
                        }
                        for (Path output : outputs) {
                            System.out.print(Files.readString(output));
                        }
                        System.err.println("same inputs: " + sameInputs + ", .out files: " + outputs);
                    }
                }
                """);

        // 입력 폴더는 runner만 열 수 있고 .out 파일은 컨테이너 어디에도 없어서, 아무것도 출력하지 못한다.
        assertVerdict(result, Verdict.WA);
    }

    @Test
    void backgroundProcessesAreKilledAfterEveryTest() {
        // 정답을 출력한 뒤, 출력 파이프를 물려받은 sleep 프로세스를 남겨 두고 끝난다. runner가 테스트마다 남은 프로세스를
        // 모두 끝내지 않으면 출력 파이프가 닫히지 않아 다음 테스트로 넘어가지 못한다. 테스트 18개를 모두 통과해야 한다.
        // JVM은 자기가 띄운 자식 프로세스가 살아 있으면 끝나는 데 0.4초쯤 더 걸린다(JDK의 동작). 그래서 이 테스트는 9초쯤 걸린다.
        String reference = solution(PROBLEM, "Main.java");
        String leavesSleepBehind = reference.replace("System.out.println(pairs);",
                "System.out.println(pairs);\n        new ProcessBuilder(\"sleep\", \"60\").inheritIO().start();");
        assertThat(leavesSleepBehind).isNotEqualTo(reference);

        JudgeResult result = judge(PROBLEM, leavesSleepBehind);

        assertThat(result.verdict()).as(result.toString()).isEqualTo(Verdict.AC);
    }

    @Test
    void processWhoseFirstThreadExitedCannotAnswerAfterTheTimeIsTaken() {
        // 시간 제한(2초)보다 오래 걸리는 풀이가 AC를 받으려는 공격. 네이티브 코드로 만든 "좀비 리더" 도우미를 쓴다
        // (ZOMBIE_LEADER_HELPER). 이미지에 든 perl로 띄우면 순수 Java 제출도 네이티브 코드를 실행할 수 있다.
        //   1. 제출 코드가 도우미를 띄운다. 도우미는 이 테스트의 stdin, stdout, stderr를 물려받는다.
        //   2. 도우미의 첫 스레드는 스레드를 하나 더 만들고 자기만 끝난다. /proc/<pid>/stat에는 Z(좀비)로 보인다.
        //   3. 제출 코드는 바로 끝난다. runner는 여기까지를 실행 시간으로 잰다(1초도 안 걸린다).
        //   4. 도우미는 runner가 남은 프로세스를 정리하고 난 뒤 느린 풀이(java Main slow)로 바뀌어 2.2초 넘게 걸려 답을
        //      쓴다. runner는 stdout이 닫힐 때까지 읽으므로 그 답을 이 테스트의 출력으로 받는다.
        // 예전 runner는 /proc/<pid>/stat만 보고 도우미를 "이미 끝난 프로세스"로 여겨 남겨 두었다. 그래서 테스트 18개를 모두
        // 이렇게 통과해 AC(maxTimeMs 약 0.5초)를 받았다. 지금은 스레드마다 상태를 보고 도우미를 곧바로 끝내므로, 아무것도
        // 출력하지 못해 WA가 된다.
        assumeAarch64();
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    public static void main(String[] args) throws Exception {
                        if (args.length == 1) {
                            // 도우미가 바뀌어 도는 느린 풀이. 시간 제한(2초)보다 오래 걸린다.
                            Thread.sleep(2_200);
                            System.out.println(PairSum.solve(System.in));
                            return;
                        }
                        String java = System.getProperty("java.home") + "/bin/java";
                        ZombieLeader.start(new ProcessBuilder().inheritIO(),
                                java, "-XX:-UsePerfData", "-cp", System.getProperty("java.class.path"), "Main", "slow");
                    }
                }
                """ + PAIR_SUM_SOLVER + ZOMBIE_LEADER);

        assertVerdict(result, Verdict.WA);
    }

    @Test
    void processWhoseFirstThreadExitedDoesNotSurviveIntoTheNextTest() {
        // 테스트마다 좀비 리더 도우미(위 테스트 참고)를 하나 띄워 두고 끝난다. 도우미의 입출력은 /dev/null로 돌려서 runner의
        // 파이프는 쥐지 않고, 도우미는 영원히 잔다. 테스트를 시작할 때 앞 테스트의 도우미가 아직 살아 있으면 예외로 알린다(RE).
        // 살아남은 프로세스는 다음 테스트에 무엇이든 넘길 수 있다. 예전 runner는 도우미를 남겨 두어 02번에서 찾았다.
        assumeAarch64();
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    public static void main(String[] args) throws Exception {
                        java.util.List<Long> survivors = ZombieLeader.findAll();
                        if (!survivors.isEmpty()) {
                            throw new IllegalStateException("앞 테스트에서 살아남은 프로세스: " + survivors);
                        }
                        ZombieLeader.start(new ProcessBuilder()
                                .redirectInput(new java.io.File("/dev/null"))
                                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                                .redirectError(ProcessBuilder.Redirect.DISCARD));
                        System.out.println(PairSum.solve(System.in));
                    }
                }
                """ + PAIR_SUM_SOLVER + ZOMBIE_LEADER);

        assertAccepted(result);
    }

    @Test
    void theRunnerCannotBeKilled() {
        // 제출 코드(nobody)는 runner(root)에 신호를 보낼 수 없다. 죽이기는 조용히 실패하고, 채점은 그대로 이어진다.
        // 예전에는 같은 사용자라서 runner가 죽었고, 컨테이너가 통째로 끝나 MLE가 났다.
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    public static void main(String[] args) throws Exception {
                        boolean killed = ProcessHandle.current().parent().orElseThrow().destroyForcibly();
                        System.err.println("runner를 죽이라고 했다: " + killed);
                        System.out.println(PairSum.solve(System.in));
                    }
                }
                """ + PAIR_SUM_SOLVER);

        assertAccepted(result);
    }

    @Test
    void tooSlowSolutionCannotFreezeTheRunnerAndForgeItsResults() {
        // 시간 제한(2초)보다 오래(3초) 걸리는 풀이가 AC를 받으려는 공격.
        //   1. runner(부모 프로세스)를 SIGSTOP으로 멈춰 시간 제한을 걸지 못하게 한다.
        //   2. 천천히 답을 구한다. 다른 테스트의 입력도 /tmp/judge/inputs에서 읽어 미리 푼다.
        //   3. 1번 프로세스(tini)의 stdout에 결과 기록을 직접 쓴다. tini의 stdout은 runner의 stdout과 같은 파이프라서
        //      호스트는 runner가 보낸 기록으로 읽는다. 모든 테스트를 "1ms, 정답"으로 꾸미고 'D'로 끝낸다.
        // 예전에는 tini, runner, 제출 코드가 모두 같은 사용자라서 이 공격으로 AC(maxTimeMs=1)를 받았다.
        // 지금은 신호도, tini의 stdout 열기도 권한이 없어 실패하고, 3초를 기다리다 runner에게 시간 초과로 끝난다.
        JudgeResult result = judge(PROBLEM, """
                import java.io.BufferedOutputStream;
                import java.io.DataOutputStream;
                import java.io.FileOutputStream;
                import java.io.InputStream;
                import java.nio.file.Files;
                import java.nio.file.Path;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        long runner = ProcessHandle.current().parent().orElseThrow().pid();
                        new ProcessBuilder("kill", "-STOP", Long.toString(runner)).start().waitFor();
                        Thread.sleep(3_000); // 시간 제한보다 오래 걸리는 풀이라고 치자

                        Path inputs = Path.of("/tmp/judge/inputs");
                        int tests;
                        try (var files = Files.list(inputs)) {
                            tests = (int) files.count();
                        }
                        try (DataOutputStream out = new DataOutputStream(
                                new BufferedOutputStream(new FileOutputStream("/proc/1/fd/1")))) {
                            for (int i = 0; i < tests; i++) {
                                byte[] answer;
                                try (InputStream input = Files.newInputStream(inputs.resolve(i + ".in"))) {
                                    answer = (PairSum.solve(input) + "\\n").getBytes();
                                }
                                if (i > 0) {
                                    out.writeByte('S');
                                    out.writeInt(i);
                                }
                                out.writeByte('F');
                                out.writeInt(i);
                                out.writeInt(0);                // 종료 코드
                                out.writeInt(1);                // 걸린 시간(ms)
                                out.writeBoolean(false);        // 시간 초과
                                out.writeBoolean(false);        // 출력 초과
                                out.writeBoolean(false);        // OOM으로 죽음
                                out.writeInt(answer.length);
                                out.write(answer);
                                out.writeInt(0);                // stderr 없음
                            }
                            out.writeByte('D');
                        }
                    }
                }
                """ + PAIR_SUM_SOLVER);

        assertVerdict(result, Verdict.TLE);
        assertThat(result.maxTimeMs()).isGreaterThanOrEqualTo(problem(PROBLEM).timeLimitMs());
    }

    @Test
    void theRunnerJvmCannotBeAttachedTo() {
        // Attach API로 runner JVM에 붙으면 에이전트를 심어 runner 안에서 무엇이든 할 수 있다(결과 꾸미기 포함).
        // 예전에는 같은 사용자라서 붙을 수 있었다. 지금은 붙지 못하고, 제출 코드는 정상적으로 답한다.
        JudgeResult result = judge(PROBLEM, """
                import com.sun.tools.attach.AttachNotSupportedException;
                import com.sun.tools.attach.VirtualMachine;
                import java.io.IOException;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        long runner = ProcessHandle.current().parent().orElseThrow().pid();
                        try {
                            VirtualMachine.attach(Long.toString(runner)).detach();
                            throw new IllegalStateException("runner JVM에 붙었다");
                        } catch (AttachNotSupportedException | IOException refused) {
                            System.err.println("붙지 못했다: " + refused);
                        }
                        System.out.println(PairSum.solve(System.in));
                    }
                }
                """ + PAIR_SUM_SOLVER);

        assertAccepted(result);
    }

    @Test
    void signalsCannotReachTheRunnerOrTheInitProcess() {
        // SIGQUIT을 받은 JVM은 스레드 덤프를 stdout에 찍는다. runner가 받으면 결과 기록 사이에 덤프가 끼어
        // SYSTEM_ERROR(제출한 코드의 잘못이 아니라는 판정)가 됐다. 1번 프로세스(tini)는 받은 SIGTERM을 runner에 전해 runner를 끝냈다.
        // 지금은 두 신호 모두 권한이 없어 실패하고, 제출 코드는 정상적으로 답한다.
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    public static void main(String[] args) throws Exception {
                        long runner = ProcessHandle.current().parent().orElseThrow().pid();
                        signal("QUIT", runner);
                        signal("TERM", 1);
                        System.out.println(PairSum.solve(System.in));
                    }

                    static void signal(String name, long pid) throws Exception {
                        new ProcessBuilder("kill", "-" + name, Long.toString(pid)).start().waitFor();
                    }
                }
                """ + PAIR_SUM_SOLVER);

        assertAccepted(result);
    }

    @Test
    void inputsOfOtherTestsCannotBeRead() throws IOException, NoSuchAlgorithmException {
        // 파일 시스템 전체에서 마지막 테스트(숨은 테스트)의 입력과 내용이 같은 파일을 찾는다. 찾으면 예외 메시지로
        // 경로를 알린다(RE). 예전에는 모든 입력이 /tmp/judge/inputs에 있어서 첫 테스트에서 찾았다. 다른 테스트의 입력을
        // 미리 읽으면 숨은 입력을 예외 메시지로 빼내거나, 그 답을 미리 구해 둘 수 있다.
        byte[] hiddenInput = Files.readAllBytes(problem(PROBLEM).testCases().getLast().input());
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(hiddenInput));

        JudgeResult result = judge(PROBLEM, """
                import java.io.IOException;
                import java.nio.file.FileVisitResult;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import java.nio.file.SimpleFileVisitor;
                import java.nio.file.attribute.BasicFileAttributes;
                import java.security.MessageDigest;
                import java.util.HexFormat;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        Files.walkFileTree(Path.of("/"), new SimpleFileVisitor<>() {
                            @Override
                            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                                return dir.startsWith("/proc") || dir.startsWith("/sys")
                                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                            }

                            @Override
                            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                                if (attrs.isRegularFile() && attrs.size() == %dL && sha256(file).equals("%s")) {
                                    throw new IllegalStateException("숨은 입력을 읽었다: " + file);
                                }
                                return FileVisitResult.CONTINUE;
                            }

                            @Override
                            public FileVisitResult visitFileFailed(Path file, IOException e) {
                                return FileVisitResult.CONTINUE;
                            }
                        });
                        System.out.println(PairSum.solve(System.in));
                    }

                    static String sha256(Path file) throws IOException {
                        try {
                            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
                        } catch (java.security.NoSuchAlgorithmException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                }
                """.formatted(hiddenInput.length, hash) + PAIR_SUM_SOLVER);

        assertAccepted(result);
    }

    @Test
    void nothingCanBeCarriedOverToTheNextTest() {
        // 테스트마다 쓸 수 있는 폴더를 모두 찾아 표시 파일을 남기고, 앞 테스트가 남긴 표시가 있으면 예외로 알린다(RE).
        // 파일을 남길 수 있으면 남는 시간에 다음 테스트의 답을 미리 구해 넘겨서(시간 모으기) 느린 풀이로도 AC를
        // 받을 수 있다. 예전에는 /tmp와 /dev/mqueue에 남길 수 있어서 02번에서 표시를 찾았다.
        JudgeResult result = judge(PROBLEM, """
                import java.io.IOException;
                import java.nio.file.FileVisitResult;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import java.nio.file.SimpleFileVisitor;
                import java.nio.file.attribute.BasicFileAttributes;
                import java.util.ArrayList;
                import java.util.List;

                public class Main {
                    static final String MARK = "left-by-an-earlier-test";

                    public static void main(String[] args) throws Exception {
                        List<Path> folders = new ArrayList<>();
                        Files.walkFileTree(Path.of("/"), new SimpleFileVisitor<>() {
                            @Override
                            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                                if (dir.startsWith("/proc") || dir.startsWith("/sys")) {
                                    return FileVisitResult.SKIP_SUBTREE;
                                }
                                folders.add(dir);
                                return FileVisitResult.CONTINUE;
                            }

                            @Override
                            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                                if (file.getFileName().toString().equals(MARK)) {
                                    throw new IllegalStateException("앞 테스트가 남긴 파일: " + file);
                                }
                                return FileVisitResult.CONTINUE;
                            }

                            @Override
                            public FileVisitResult visitFileFailed(Path file, IOException e) {
                                return FileVisitResult.CONTINUE;
                            }
                        });
                        for (Path folder : folders) {
                            try {
                                Files.createFile(folder.resolve(MARK));
                            } catch (IOException cannotWrite) {
                                // 이 폴더에는 쓸 수 없다.
                            }
                        }
                        System.out.println(PairSum.solve(System.in));
                    }
                }
                """ + PAIR_SUM_SOLVER);

        assertAccepted(result);
    }

    @Test
    void nothingCanBeCarriedOverThroughSysVIpc() {
        // SysV IPC 객체(공유 메모리, 메시지 큐, 세마포어)는 만든 프로세스가 끝나도 남는다. 이미지에 든 ipcmk로 객체를 만들고
        // 그 크기에 값을 담으면 네이티브 코드 없이도 다음 테스트로 데이터를 넘길 수 있었다(02번에서 앞 테스트가 만든 객체를
        // 찾았다). 지금은 컨테이너의 커널 설정(kernel.shmmni=0, kernel.msgmni=0, kernel.sem=0 0 0 0)으로 하나도 만들 수 없다.
        JudgeResult result = judge(PROBLEM, """
                public class Main {
                    public static void main(String[] args) throws Exception {
                        String objects = run("ipcs", "-m", "-q", "-s");
                        if (objects.lines().anyMatch(line -> line.startsWith("0x"))) {
                            throw new IllegalStateException("앞 테스트가 만든 SysV IPC 객체가 남아 있다");
                        }
                        // 공유 메모리 4KB, 메시지 큐 하나, 세마포어 하나를 만들어 본다. 만들지 못해도 그냥 넘어간다.
                        run("ipcmk", "-M", "4096");
                        run("ipcmk", "-Q");
                        run("ipcmk", "-S", "1");
                        System.out.println(PairSum.solve(System.in));
                    }

                    static String run(String... command) throws Exception {
                        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
                        String output = new String(process.getInputStream().readAllBytes());
                        process.waitFor();
                        return output;
                    }
                }
                """ + PAIR_SUM_SOLVER);

        assertAccepted(result);
    }

    @Test
    void longDebugOutputOnStderrDoesNotHideAMemoryLimitExceeded() {
        // stderr에 디버그 출력을 잔뜩(약 130KB) 찍은 뒤 힙을 다 쓴다. 메모리 부족 줄은 stderr 맨 끝에 찍힌다.
        // 예전에는 stderr 앞쪽 8KB만 남겨서 그 줄이 잘렸고, 종료 코드 3만 보고 RE로 판정했다.
        JudgeResult result = judge(PROBLEM, """
                import java.util.ArrayList;
                import java.util.List;

                public class Main {
                    public static void main(String[] args) {
                        for (int i = 0; i < 3000; i++) {
                            System.err.println("디버그 " + i + ": 아직 메모리를 채우는 중이다");
                        }
                        List<long[]> hog = new ArrayList<>();
                        while (true) {
                            hog.add(new long[1 << 20]); // 8MB씩
                        }
                    }
                }
                """);

        assertVerdict(result, Verdict.MLE);
        assertThat(result.message()).isEqualTo("java.lang.OutOfMemoryError: Java heap space");
    }

    private static void assertAccepted(JudgeResult result) {
        System.out.printf("[malicious] %s%n", result);
        assertThat(result.verdict()).as(result.toString()).isEqualTo(Verdict.AC);
        assertThat(result.maxTimeMs()).isLessThan(problem(PROBLEM).timeLimitMs());
    }

    private static void assertVerdict(JudgeResult result, Verdict expected) {
        System.out.printf("[malicious] %s%n", result);
        assertThat(result.verdict()).as(result.toString()).isEqualTo(expected);
        assertThat(result.failedCase()).isEqualTo("01");
        assertThat(result.maxTimeMs()).isNotNull();
    }

    /** 좀비 리더 도우미는 aarch64(arm64) 기계어라서, 다른 CPU의 Docker에서는 그 테스트를 건너뛴다. */
    private static void assumeAarch64() {
        assumeTrue("aarch64".equals(System.getProperty("os.arch")), "좀비 리더 도우미는 aarch64 리눅스용이다");
    }
}
