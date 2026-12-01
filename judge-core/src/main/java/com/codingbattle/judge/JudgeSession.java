package com.codingbattle.judge;

import com.codingbattle.common.problem.TestCase;
import com.codingbattle.judge.RunnerProtocol.Compiled;
import com.codingbattle.judge.RunnerProtocol.ProtocolException;
import com.codingbattle.judge.RunnerProtocol.RecordReader;
import com.codingbattle.judge.RunnerProtocol.TestRunReport;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 제출 하나를 채점하는 동안의 상태. 만들어 둔 컨테이너에 붙은 {@code docker start -a -i} 프로세스 하나와,
 * 그 입출력을 하나씩 맡는 스레드 셋으로 이루어진다.
 * <ul>
 *   <li>stdout 스레드: runner가 보내는 기록을 읽으며 테스트마다 판정한다. 처음 실패한 테스트에서 멈춘다.</li>
 *   <li>stdin 스레드: 요청(소스 코드와 테스트 입력)을 써 넣는다. stdout 스레드가 runner의 인사('H')를 받고
 *       버전이 맞는지 확인한 뒤에야 시작한다. 옛 이미지의 runner에는 제출 코드를 보내지 않는다.</li>
 *   <li>stderr 스레드: docker CLI의 오류 메시지를 앞부분만 모아 둔다. 다 읽어 줘야 docker가 막히지 않는다.</li>
 * </ul>
 * {@link #run()}을 부른 스레드는 전체 제한 시간까지 stdout 스레드의 판정을 기다린다. {@link #close()}는 무슨 일이
 * 있었든 컨테이너가 남지 않게 정리한다.
 */
final class JudgeSession implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(JudgeSession.class);

    /** 컨테이너를 없앤 뒤 stdout 스레드의 마무리나 docker CLI의 종료를 기다리는 시간. */
    private static final long SHUTDOWN_WAIT_MS = 10_000;
    private static final int DOCKER_ERRORS_LIMIT = 8 * 1024;
    /** docker 명령 자체가 실패할 때(데몬 오류 등) docker CLI가 쓰는 종료 코드. */
    private static final int DOCKER_FAILED = 125;
    /** SIGKILL(9)로 죽은 프로세스의 종료 코드(128 + 9). 컨테이너가 메모리 부족으로 죽으면 이 값이 나온다. */
    private static final int KILLED = 137;
    /**
     * 바깥에서 docker CLI를 멈췄을 때의 종료 코드. api를 끄는 신호는 채점 중인 docker start -a에도 간다.
     * ./gradlew :api:bootRun을 Ctrl+C로 끄면 Gradle이 api의 자식 프로세스에 SIGTERM을 보내고, 터미널에서 java -jar를
     * Ctrl+C로 끄면 프로세스 그룹 전체가 SIGINT를 받고, IntelliJ의 Stop은 프로세스 트리 전체에 SIGINT를 보낸다.
     * 지금의 docker CLI는 받은 신호를 컨테이너로 넘기고 0으로 끝난다. CLI에 따라 컨테이너의 종료 코드 130(SIGINT),
     * 143(SIGTERM)을 돌려주기도 한다.
     */
    private static final Set<Integer> STOPPED_FROM_OUTSIDE = Set.of(0, 130, 143);

    /** stdout 스레드가 어디까지 왔는지. 컨테이너가 갑자기 끝났을 때 어떤 판정을 낼지 정하는 데 쓴다. */
    private enum Stage { STARTING, COMPILING, RUNNING_TEST, BETWEEN_TESTS }

    private final String containerName;
    private final Process docker;
    private final DockerCli dockerCli;
    private final String image;
    private final String sourceCode;
    private final List<TestCase> testCases;
    private final SandboxLimits limits;
    private final ByteArrayOutputStream dockerErrors = new ByteArrayOutputStream();

    // 아래 넷은 stdout 스레드와 run()을 부른 스레드가 함께 본다.
    private volatile Stage stage = Stage.STARTING;
    private volatile boolean deadlinePassed;
    private volatile boolean abandoned;
    private volatile boolean runnerFinished;

    // 아래 셋은 stdout 스레드만 쓴다.
    private int runningTest = -1;
    private long runningSinceNanos;
    private int maxTimeMs;

    private Thread stderrThread;
    private boolean interrupted;

    JudgeSession(String containerName, Process docker, DockerCli dockerCli, String image, JudgeRequest request,
                 SandboxLimits limits) {
        this.containerName = containerName;
        this.docker = docker;
        this.dockerCli = dockerCli;
        this.image = image;
        this.sourceCode = request.sourceCode();
        this.testCases = request.problem().testCases();
        this.limits = limits;
    }

    JudgeResult run() {
        stderrThread = startThread("stderr", this::collectDockerErrors);
        CompletableFuture<JudgeResult> verdict = new CompletableFuture<>();
        startThread("stdout", () -> {
            try {
                verdict.complete(readRecords());
            } catch (Throwable e) {
                verdict.completeExceptionally(e);
            } finally {
                // 판정이 일찍 나서 그만 읽어도, docker CLI가 가득 찬 출력 파이프에 막혀 멈추지 않게 끝까지 읽어 버린다.
                discardRest(docker.getInputStream());
            }
        });

        try {
            return verdict.get(limits.deadlineMs(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // runner가 멈췄다. 컨테이너를 없애면 stdout 스레드가 스트림 끝을 만나 어디까지 했는지 보고 판정을 마무리한다.
            log.warn("judge container {} passed its deadline of {} ms", containerName, limits.deadlineMs());
            deadlinePassed = true;
            dockerCli.forceRemove(containerName);
            return awaitAfterRemoval(verdict);
        } catch (InterruptedException e) {
            // 부른 쪽이 기다리기를 그만뒀다. close()가 컨테이너를 없애고, stdout 스레드는 조용히 끝난다.
            interrupted = true;
            abandoned = true;
            return systemError(JudgeMessages.INTERRUPTED);
        } catch (ExecutionException e) {
            log.error("judging in {} failed", containerName, e.getCause());
            return systemError("채점기 내부 오류: " + e.getCause());
        }
    }

    private JudgeResult awaitAfterRemoval(CompletableFuture<JudgeResult> verdict) {
        try {
            return verdict.get(SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            interrupted = true;
            return systemError(JudgeMessages.INTERRUPTED);
        } catch (TimeoutException | ExecutionException e) {
            return systemError(JudgeMessages.JUDGE_STUCK);
        }
    }

    // ---------------------------------------------------------------- stdin, stderr

    private void writeRequest() {
        try (OutputStream stdin = docker.getOutputStream()) {
            RunnerProtocol.writeRequest(stdin, sourceCode, testCases, limits);
        } catch (IOException e) {
            // 컨테이너가 먼저 끝났다(시작하지 못했거나 이미 정리됐다). 무슨 일인지는 stdout 쪽에서 판단한다.
            log.debug("could not write the request to {}: {}", containerName, e.toString());
        }
    }

    private void collectDockerErrors() {
        byte[] buffer = new byte[4096];
        try (InputStream errors = docker.getErrorStream()) {
            int read;
            while ((read = errors.read(buffer)) != -1) {
                synchronized (dockerErrors) {
                    dockerErrors.write(buffer, 0, Math.min(read, DOCKER_ERRORS_LIMIT - dockerErrors.size()));
                }
            }
        } catch (IOException e) {
            // docker 프로세스가 끝났다.
        }
    }

    private String dockerErrorText() {
        try {
            stderrThread.join(1_000); // docker가 끝난 직후라면 남은 오류 메시지를 마저 읽을 시간을 준다
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        synchronized (dockerErrors) {
            return dockerErrors.toString(StandardCharsets.UTF_8).strip();
        }
    }

    // ---------------------------------------------------------------- stdout: 판정

    private JudgeResult readRecords() {
        RecordReader reader = new RecordReader(docker.getInputStream());
        try {
            int runnerVersion = reader.readHello();
            if (runnerVersion != RunnerProtocol.VERSION) {
                log.warn("judge image {} has runner protocol version {}, expected {}",
                        image, runnerVersion, RunnerProtocol.VERSION);
                return systemError(JudgeMessages.imageOutdated(image));
            }
            startThread("stdin", this::writeRequest);
            stage = Stage.COMPILING;
            Compiled compiled = reader.readCompiled();
            if (compiled.status() != RunnerProtocol.COMPILE_OK) {
                JudgeResult result = compileError(compiled);
                runnerFinished = readDoneQuietly(reader);
                return result;
            }
            for (int i = 0; i < testCases.size(); i++) {
                reader.expectStarted(i);
                runningTest = i;
                runningSinceNanos = System.nanoTime();
                stage = Stage.RUNNING_TEST;

                TestRunReport report = reader.readFinished(i, limits.outputLimitBytes(i));
                stage = Stage.BETWEEN_TESTS;
                maxTimeMs = Math.max(maxTimeMs, report.timeMs());
                byte[] expectedOutput = Files.readAllBytes(testCases.get(i).output());
                TestCaseJudge.Outcome outcome = TestCaseJudge.judge(report, expectedOutput, limits.timeLimitMs());
                if (!outcome.passed()) {
                    // 처음 실패한 테스트가 전체 판정이다. 남은 테스트는 돌릴 필요가 없어 close()가 컨테이너를 없앤다.
                    return failedAt(i, outcome.verdict(), outcome.message());
                }
            }
            reader.expectDone();
            runnerFinished = true;
            return new JudgeResult(Verdict.AC, null, maxTimeMs, null);
        } catch (EOFException e) {
            return containerEndedEarly();
        } catch (ProtocolException e) {
            log.warn("judge container {} broke the runner protocol: {} / docker: {}",
                    containerName, e.getMessage(), dockerErrorText());
            return systemError("채점기와 주고받는 데이터가 올바르지 않아요: " + e.getMessage());
        } catch (IOException e) {
            log.warn("judging in {} failed", containerName, e);
            return systemError("채점 결과를 읽지 못했어요: " + e);
        }
    }

    private static JudgeResult compileError(Compiled compiled) throws ProtocolException {
        String message = switch (compiled.status()) {
            case RunnerProtocol.COMPILE_ERROR -> compiled.message().isBlank()
                    ? JudgeMessages.COMPILE_FAILED
                    : JudgeMessages.truncate(compiled.message().strip(), JudgeMessages.MAX_MESSAGE_BYTES);
            case RunnerProtocol.COMPILE_TIMEOUT -> JudgeMessages.COMPILE_TIMEOUT;
            case RunnerProtocol.COMPILE_PACKAGE_DECLARED -> JudgeMessages.PACKAGE_DECLARED;
            case RunnerProtocol.COMPILE_NO_MAIN_CLASS -> JudgeMessages.NO_MAIN_CLASS;
            default -> throw new ProtocolException("unknown compile status " + compiled.status());
        };
        return new JudgeResult(Verdict.CE, null, null, message);
    }

    /** 컴파일 실패 뒤에 runner가 보내는 'D'를 읽는다. 읽지 못해도 판정(CE)은 그대로다. */
    private static boolean readDoneQuietly(RecordReader reader) {
        try {
            reader.expectDone();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** 'D'를 받기 전에 컨테이너의 출력이 끊겼다. 언제 끊겼는지와 docker의 종료 코드로 판정한다. */
    private JudgeResult containerEndedEarly() {
        if (abandoned) {
            return systemError(JudgeMessages.INTERRUPTED); // 아무도 이 결과를 보지 않는다
        }
        Integer exitCode = dockerExitCode();
        if (stage == Stage.RUNNING_TEST) {
            maxTimeMs = Math.max(maxTimeMs, (int) TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - runningSinceNanos));
        }
        if (deadlinePassed) {
            // 전체 제한 시간이 지나 우리가 컨테이너를 없앴다.
            return switch (stage) {
                case RUNNING_TEST -> failedAt(runningTest, Verdict.TLE, null);
                case COMPILING -> systemError(JudgeMessages.COMPILE_STAGE_STUCK);
                default -> systemError(JudgeMessages.JUDGE_STUCK);
            };
        }
        if (stage == Stage.STARTING) {
            return startFailure(exitCode);
        }
        if (exitCode != null && STOPPED_FROM_OUTSIDE.contains(exitCode)) {
            // runner는 'D'를 보낸 뒤에만 0으로 끝나고, 제출 코드(nobody)는 runner(root)에 신호를 보낼 수 없다. 그러니 'D' 없이
            // 끊겼는데 이 종료 코드라면, 서버를 끄는 신호(Ctrl+C, IntelliJ의 Stop)가 docker CLI에도 가서 채점이 끊긴 것이다.
            // 제출 코드의 잘못이 아니므로 RE로 남기지 않는다.
            log.warn("judge container {} was stopped from outside at stage {} (docker exit code {})",
                    containerName, stage, exitCode);
            return systemError(JudgeMessages.INTERRUPTED);
        }
        if (stage == Stage.RUNNING_TEST && exitCode != null && exitCode != DOCKER_FAILED) {
            // 테스트를 돌리던 중에 컨테이너가 통째로 죽었다. 우리가 죽인 것도 바깥에서 멈춘 것도 아니고(바로 위), 제출 코드
            // (nobody)는 runner(root)에 신호를 보낼 수 없다. 그러니 SIGKILL이면 커널이 메모리 부족(OOM)으로 runner를 죽인 것이다.
            return exitCode == KILLED
                    ? failedAt(runningTest, Verdict.MLE, JudgeMessages.KILLED_FOR_MEMORY)
                    : failedAt(runningTest, Verdict.RE, JudgeMessages.containerDiedDuringTest(exitCode));
        }
        log.warn("judge container {} ended early at stage {} (docker exit code {}): {}",
                containerName, stage, exitCode, dockerErrorText());
        return systemError("채점 컨테이너가 예상보다 일찍 끝났어요(docker 종료 코드 " + exitCode + ").");
    }

    /** runner가 인사('H')도 하지 못했다. Docker가 꺼졌는지, 이미지가 없는지 차례로 확인한다. */
    private JudgeResult startFailure(Integer exitCode) {
        String errors = dockerErrorText();
        log.warn("judge container {} did not start (docker exit code {}): {}", containerName, exitCode, errors);
        String cause = dockerCli.explainFailure(image);
        if (cause != null) {
            return systemError(cause);
        }
        return systemError("채점 컨테이너를 시작하지 못했어요(docker 종료 코드 " + exitCode + "): "
                + errors.lines().findFirst().orElse(""));
    }

    private JudgeResult failedAt(int testIndex, Verdict verdict, String message) {
        return new JudgeResult(verdict, testCases.get(testIndex).name(), maxTimeMs, message);
    }

    private static JudgeResult systemError(String message) {
        return new JudgeResult(Verdict.SYSTEM_ERROR, null, null,
                JudgeMessages.truncate(message, JudgeMessages.MAX_MESSAGE_BYTES));
    }

    /** 출력이 끊긴 뒤 docker CLI가 끝나기를 잠깐 기다려 종료 코드를 얻는다. 끝나지 않으면 null. */
    private Integer dockerExitCode() {
        try {
            return docker.waitFor(SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS) ? docker.exitValue() : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    // ---------------------------------------------------------------- 정리

    /**
     * 컨테이너가 남지 않게 한다. runner가 끝까지 마쳐 스스로 끝났으면 --rm이 이미 지웠으니 docker CLI가 끝나기만
     * 기다린다. 판정이 일찍 났거나 무언가 잘못됐으면 docker rm --force로 없애고, docker CLI까지 끝낸다.
     */
    @Override
    public void close() {
        // 정리하는 동안 waitFor가 인터럽트 때문에 바로 끝나면 안 된다. 인터럽트 표시는 다 정리한 뒤 되살린다.
        boolean wasInterrupted = Thread.interrupted();
        try {
            boolean exitedByItself = runnerFinished && waitForDocker() && docker.exitValue() == 0;
            if (!exitedByItself) {
                dockerCli.forceRemove(containerName);
                if (!waitForDocker()) {
                    // 컨테이너가 없어졌는데도 docker CLI가 끝나지 않는다. 데몬이 느렸을 수 있으니 CLI를 끝내고 한 번 더 지운다.
                    docker.destroyForcibly();
                    waitForDocker();
                    dockerCli.forceRemove(containerName);
                }
            }
        } finally {
            if (wasInterrupted || interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private boolean waitForDocker() {
        try {
            return docker.waitFor(SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            interrupted = true; // 정리는 마저 하고 끝에 되살린다
            return !docker.isAlive();
        }
    }

    // ---------------------------------------------------------------- 도우미

    private Thread startThread(String role, Runnable task) {
        return Thread.ofPlatform().daemon().name(containerName + "-" + role).start(task);
    }

    private static void discardRest(InputStream stream) {
        try (stream) {
            stream.transferTo(OutputStream.nullOutputStream());
        } catch (IOException e) {
            // 이미 닫혔다.
        }
    }
}
