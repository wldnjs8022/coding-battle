package com.codingbattle.judge;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.common.judge.Verdict;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 동시 채점, 이미지·Docker가 없을 때, runner가 제 역할을 못 할 때를 위한 안전장치, 그리고 서버를 끄는 신호에 채점이 끊길 때를
 * 확인한다.
 */
class DockerJudgeLifecycleTest extends DockerJudgeTestSupport {

    private static final String MISSING_IMAGE = "coding-battle/judge-java:does-not-exist";
    private static final String INFINITE_LOOP = """
            public class Main {
                public static void main(String[] args) {
                    while (true) {
                    }
                }
            }
            """;

    @Test
    void twoSubmissionsJudgedAtTheSameTimeBothGetTheirOwnVerdict() throws Exception {
        String correct = solution("pair-sum", "Main.java");
        String countsInInt = correct.replace("long pairs = 0;", "int pairs = 0;");
        ExecutorService callers = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<JudgeResult> accepted = callers.submit(() -> {
                start.await();
                return judge("pair-sum", correct);
            });
            Future<JudgeResult> wrong = callers.submit(() -> {
                start.await();
                return judge("pair-sum", countsInInt);
            });
            start.countDown();

            assertThat(accepted.get(2, TimeUnit.MINUTES).verdict()).isEqualTo(Verdict.AC);
            JudgeResult wrongResult = wrong.get(2, TimeUnit.MINUTES);
            assertThat(wrongResult.verdict()).isEqualTo(Verdict.WA);
            assertThat(wrongResult.failedCase()).isEqualTo("11");
        } finally {
            callers.shutdownNow();
        }
    }

    @Test
    void imageIsAvailableOnlyWhenTheTagExists() {
        assertThat(JUDGE.isImageAvailable()).isTrue();
        assertThat(recordingJudge(new DockerJudgeSettings("docker", MISSING_IMAGE)).isImageAvailable()).isFalse();
    }

    @Test
    void missingImageIsSystemErrorThatNamesTheBuildCommand() {
        DockerJudge judge = recordingJudge(new DockerJudgeSettings("docker", MISSING_IMAGE));

        JudgeResult result = judge.judge(new JudgeRequest(problem("pair-sum"), solution("pair-sum", "Main.java")));

        assertThat(result.verdict()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.message()).contains(MISSING_IMAGE).contains("./gradlew :judge-core:buildJudgeImage");
        assertThat(result.failedCase()).isNull();
        assertThat(result.maxTimeMs()).isNull();
    }

    @Test
    void missingDockerCommandIsSystemError() {
        DockerJudge judge = recordingJudge(new DockerJudgeSettings("/nonexistent/docker", IMAGE));

        assertThat(judge.isImageAvailable()).isFalse();
        JudgeResult result = judge.judge(new JudgeRequest(problem("pair-sum"), solution("pair-sum", "Main.java")));
        assertThat(result.verdict()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.message()).contains("/nonexistent/docker");
    }

    @Test
    void unreachableDockerDaemonIsSystemError(@TempDir Path dir) throws IOException {
        // 데몬 주소만 없는 소켓으로 바꿔 진짜 docker를 부르는 스크립트. Docker를 끄지 않고 "Docker가 꺼진" 상황을 만든다.
        Path dockerWithoutDaemon = dir.resolve("docker-without-daemon");
        Files.writeString(dockerWithoutDaemon,
                "#!/bin/sh\nDOCKER_HOST=unix:///nonexistent/docker.sock exec docker \"$@\"\n");
        assertThat(dockerWithoutDaemon.toFile().setExecutable(true)).isTrue();
        DockerJudge judge = recordingJudge(new DockerJudgeSettings(dockerWithoutDaemon.toString(), IMAGE));

        assertThat(judge.isImageAvailable()).isFalse();
        JudgeResult result = judge.judge(new JudgeRequest(problem("pair-sum"), solution("pair-sum", "Main.java")));
        assertThat(result.verdict()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.message()).isEqualTo("Docker에 연결할 수 없어요. Docker Desktop이 켜져 있는지 확인해 주세요.");
    }

    @Test
    void imageWithoutTheRunnerIsSystemError() {
        // 채점 이미지의 바탕 이미지. runner 대신 jshell이 떠서 프로토콜과 상관없는 환영 문구를 출력한다.
        DockerJudge judge = recordingJudge(new DockerJudgeSettings("docker", "eclipse-temurin:21-jdk"));

        JudgeResult result = judge.judge(new JudgeRequest(problem("pair-sum"), solution("pair-sum", "Main.java")));

        assertThat(result.verdict()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.message()).startsWith("채점기와 주고받는 데이터가 올바르지 않아요");
    }

    @Test
    void sourceLongerThanOneMegabyteIsRejectedWithoutStartingAContainer() {
        String huge = "// " + "x".repeat(1024 * 1024) + "\n" + solution("pair-sum", "Main.java");

        JudgeResult result = judge("pair-sum", huge);

        assertThat(result.verdict()).isEqualTo(Verdict.CE);
        assertThat(result.message()).isEqualTo("소스 코드가 너무 길어요. 1MB까지 받을 수 있어요.");
    }

    @Test
    void compilationThatTakesTooLongIsCompileError() {
        // runner가 javac를 기다려 주는 시간을 1ms로 줄인다. javac는 그 안에 끝날 수 없다.
        DockerJudge judge = recordingJudge(limits -> new SandboxLimits(limits.timeLimitMs(), 1, limits.heapMb(),
                limits.memoryMb(), limits.tmpfsMb(), limits.outputLimits(), limits.deadlineMs()));

        JudgeResult result = judge.judge(new JudgeRequest(problem("pair-sum"), solution("pair-sum", "Main.java")));

        assertThat(result.verdict()).isEqualTo(Verdict.CE);
        assertThat(result.message()).isEqualTo("컴파일 시간이 너무 오래 걸려요.");
    }

    @Test
    void hostDeadlineEndsATestThatTheRunnerDidNotStop() {
        // 테스트 하나에 10초를 주는 문제로 바꾸고 호스트의 전체 제한 시간은 3초로 줄인다. runner가 시간 제한으로
        // 끝내기 전에 호스트의 안전장치가 먼저 컨테이너를 없앤다. runner가 멈춰 버린 경우와 같은 상황이다.
        DockerJudge judge = recordingJudge(limits -> withDeadline(limits, 3_000));

        JudgeResult result = judge.judge(new JudgeRequest(withTimeLimit(problem("pair-sum"), 10_000), INFINITE_LOOP));

        assertThat(result.verdict()).as(result.toString()).isEqualTo(Verdict.TLE);
        assertThat(result.failedCase()).isEqualTo("01");
        assertThat(result.maxTimeMs()).isPositive().isLessThan(10_000);
    }

    @Test
    void hostDeadlineBeforeAnyTestRunsIsSystemError() {
        DockerJudge judge = recordingJudge(limits -> withDeadline(limits, 1));

        JudgeResult result = judge.judge(new JudgeRequest(problem("pair-sum"), solution("pair-sum", "Main.java")));

        assertThat(result.verdict()).isEqualTo(Verdict.SYSTEM_ERROR);
        // 제한 시간이 지나 채점기가 스스로 멈춘 것은 바깥에서 끊은 것이 아니다. 다시 채점해도 같으니 그대로 결과로 보낸다.
        assertThat(result.interrupted()).isFalse();
    }

    @Test
    void interruptingTheCallerStopsJudgingAndKeepsTheInterruptFlag() throws Exception {
        AtomicReference<JudgeResult> result = new AtomicReference<>();
        AtomicBoolean interruptedAfterwards = new AtomicBoolean();
        Thread caller = new Thread(() -> {
            result.set(JUDGE.judge(new JudgeRequest(withTimeLimit(problem("pair-sum"), 10_000), INFINITE_LOOP)));
            interruptedAfterwards.set(Thread.currentThread().isInterrupted());
        });
        caller.start();
        Thread.sleep(1_500); // 컨테이너가 뜨고 첫 테스트가 돌기 시작할 시간

        caller.interrupt();
        caller.join(30_000);

        assertThat(caller.isAlive()).isFalse();
        assertThat(result.get().verdict()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.get().message()).isEqualTo("채점이 중단됐어요.");
        assertThat(result.get().interrupted()).isTrue();
        assertThat(interruptedAfterwards).isTrue();
    }

    @Test
    void signalToTheDockerCliIsSystemErrorNotTheSubmissionsFault() throws Exception {
        // ./gradlew :judge-worker:bootRun을 Ctrl+C로 끄면 Gradle이 워커의 자손 프로세스에도 SIGTERM을 보낸다(java -jar를
        // 터미널에서 Ctrl+C로 끄면 프로세스 그룹 전체가 SIGINT를 받는다). 채점 중인 docker start -a도 그 신호를 받아 컨테이너로
        // 넘기고 끝난다. runner가 테스트를 돌리다 끊긴 것처럼 보이지만 제출 코드의 잘못이 아니므로 SYSTEM_ERROR여야 한다.
        // 예전에는 RE("실행 중에 채점 환경이 비정상 종료됐어요(docker 종료 코드 0).")가 되어 맞는 코드도 런타임 에러로 남았다.
        AtomicReference<JudgeResult> result = new AtomicReference<>();
        Thread caller = new Thread(() ->
                result.set(JUDGE.judge(new JudgeRequest(withTimeLimit(problem("pair-sum"), 10_000), INFINITE_LOOP))));
        caller.start();
        Thread.sleep(3_000); // 컨테이너가 뜨고 컴파일을 마쳐 첫 테스트가 도는 중일 시간

        ProcessHandle dockerStart = ProcessHandle.current().descendants()
                .filter(process -> process.info().arguments()
                        .map(arguments -> List.of(arguments).containsAll(List.of("start", "--attach")))
                        .orElse(false))
                .findFirst()
                .orElseThrow(() -> new AssertionError("docker start --attach 프로세스가 없다"));
        dockerStart.destroy(); // SIGTERM. Gradle이 보내는 것과 같다
        caller.join(30_000);

        assertThat(caller.isAlive()).isFalse();
        assertThat(result.get().verdict()).as(result.get().toString()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.get().message()).isEqualTo("채점이 중단됐어요.");
        // 2단계의 워커는 이 표시를 보고 결과를 보내지 않은 채 요청을 큐에 돌려놓는다. 끈 워커를 다시 켜면 다시 채점한다.
        assertThat(result.get().interrupted()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {130, 143})
    void signalToDockerCreateIsInterruptedAndStillRemovesTheContainer(int createExitCode, @TempDir Path dir)
            throws IOException {
        // 끄는 신호가 docker create에 닿았다. 신호에 끝난 docker CLI의 종료 코드(130은 SIGINT, 143은 SIGTERM)를 내는 가짜
        // docker로 흉내 내고, 불린 명령을 적어 둔다. 만들기가 끊긴 것이지 Docker나 이미지의 문제가 아니므로, 원인을 찾지 않고
        // interrupted로 돌려줘야 워커가 결과를 보내지 않고 요청을 돌려놓는다.
        Path calls = dir.resolve("calls.txt");
        Path docker = script(dir.resolve("docker-create-stopped"), """
                echo "$@" >> '%s'
                if [ "$1" = create ]; then exit %d; fi
                """.formatted(calls, createExitCode));
        DockerJudge judge = recordingJudge(new DockerJudgeSettings(docker.toString(), IMAGE));

        JudgeResult result = judge.judge(new JudgeRequest(problem("pair-sum"), solution("pair-sum", "Main.java")));

        assertThat(result.verdict()).as(result.toString()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.message()).isEqualTo("채점이 중단됐어요.");
        assertThat(result.interrupted()).isTrue();
        // 데몬이 이미 만들었을 수도 있으니 그 이름으로 지우기만 한다. 시작하지도, 원인(docker version 등)을 찾지도 않는다.
        List<String> commands = Files.readAllLines(calls);
        assertThat(commands).hasSize(2);
        assertThat(commands.getFirst()).startsWith("create ");
        String containerName = commands.getFirst().replaceFirst(".* --name (\\S+) .*", "$1");
        assertThat(commands.getLast()).isEqualTo("rm --force " + containerName);
    }

    @Test
    void signalToDockerStartBeforeTheRunnerSaysHelloIsInterruptedAndLeavesNoContainer(@TempDir Path dir)
            throws IOException {
        // 끄는 신호가 runner의 인사보다 먼저 docker start에 닿은 경우. create와 rm은 진짜 docker가 하고, docker start만
        // 스스로에게 SIGTERM을 보내 끝난다. 신호에 끝난 프로세스의 종료 코드를 Java는 128 + 신호 번호(143)로 본다.
        // 진짜로 만든 컨테이너가 남지 않았는지는 테스트가 끝날 때마다 leavesNoJudgeContainerBehind가 본다.
        Path docker = script(dir.resolve("docker-start-stopped"), """
                if [ "$1" = start ]; then kill -TERM $$; fi
                exec docker "$@"
                """);
        DockerJudge judge = recordingJudge(new DockerJudgeSettings(docker.toString(), IMAGE));

        JudgeResult result = judge.judge(new JudgeRequest(problem("pair-sum"), solution("pair-sum", "Main.java")));

        assertThat(result.verdict()).as(result.toString()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.message()).isEqualTo("채점이 중단됐어요.");
        assertThat(result.interrupted()).isTrue();
    }

    /** docker 명령 자리에 넣을 sh 스크립트를 만든다. */
    private static Path script(Path file, String body) throws IOException {
        Files.writeString(file, "#!/bin/sh\n" + body);
        assertThat(file.toFile().setExecutable(true)).isTrue();
        return file;
    }

    private static SandboxLimits withDeadline(SandboxLimits limits, long deadlineMs) {
        return new SandboxLimits(limits.timeLimitMs(), limits.compileTimeoutMs(), limits.heapMb(), limits.memoryMb(),
                limits.tmpfsMb(), limits.outputLimits(), deadlineMs);
    }
}
