package com.codingbattle.judge;

import static org.assertj.core.api.Assertions.assertThat;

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

/**
 * 동시 채점, 이미지·Docker가 없을 때, 그리고 runner가 제 역할을 못 할 때를 위한 안전장치를 확인한다.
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
        assertThat(interruptedAfterwards).isTrue();
    }

    @Test
    void signalToTheDockerCliIsSystemErrorNotTheSubmissionsFault() throws Exception {
        // ./gradlew :api:bootRun을 Ctrl+C로 끄면 Gradle이 api의 자식 프로세스에도 SIGTERM을 보낸다(java -jar를 터미널에서
        // Ctrl+C로 끄면 프로세스 그룹 전체가 SIGINT를 받는다). 채점 중인 docker start -a도 그 신호를 받아 컨테이너로 넘기고
        // 끝난다. runner가 테스트를 돌리다 끊긴 것처럼 보이지만 제출 코드의 잘못이 아니므로 SYSTEM_ERROR여야 한다.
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
    }

    private static SandboxLimits withDeadline(SandboxLimits limits, long deadlineMs) {
        return new SandboxLimits(limits.timeLimitMs(), limits.compileTimeoutMs(), limits.heapMb(), limits.memoryMb(),
                limits.tmpfsMb(), limits.outputLimits(), deadlineMs);
    }
}
