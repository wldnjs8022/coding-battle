package com.codingbattle.judge;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.TestCase;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 진짜 Docker 대신 바이트를 정해 둔 가짜 docker 프로세스로 JudgeSession의 흐름을 확인한다. */
class JudgeSessionTest {

    private static final String IMAGE = "coding-battle/judge-java:1";

    @TempDir
    Path dir;

    @Test
    void runnerOfAnOldImageNeverReceivesTheSourceCode() throws IOException {
        // 옛 이미지의 runner는 제출 코드를 root로 실행하거나(1) 남은 프로세스를 다 정리하지 못한다(2).
        // 버전이 다르면 요청을 한 바이트도 보내지 않고 끝내야 한다.
        FakeDockerProcess docker = new FakeDockerProcess(hello(RunnerProtocol.VERSION - 1), 0);

        JudgeResult result = judge(docker);

        assertThat(result.verdict()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.message()).contains(IMAGE).contains("./gradlew :judge-core:buildJudgeImage");
        assertThat(docker.writtenToStdin()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 130, 143})
    void dockerStoppedFromOutsideDuringATestIsSystemErrorNotTheSubmissionsFault(int dockerExitCode)
            throws IOException {
        // api를 Ctrl+C로 끄면(bootRun, java -jar, IntelliJ의 Stop) 그 신호가 채점 중인 docker start -a 프로세스에도 간다.
        // docker CLI는 신호를 컨테이너로 넘기고 종료 코드 0으로 끝난다(CLI에 따라 컨테이너의 130, 143을 돌려준다).
        // runner는 테스트를 돌리던 중에 끊긴다. 제출 코드의 잘못이 아니므로 RE가 아니라 SYSTEM_ERROR다.
        FakeDockerProcess docker = new FakeDockerProcess(runnerStartedTheFirstTest(), dockerExitCode);

        JudgeResult result = judge(docker);

        assertThat(result.verdict()).as(result.toString()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.message()).isEqualTo("채점이 중단됐어요.");
        assertThat(result.failedCase()).isNull();
        assertThat(result.maxTimeMs()).isNull();
    }

    @Test
    void containerKilledDuringATestIsStillMemoryLimitExceeded() throws IOException {
        // SIGKILL(137)은 다르다. 호스트도 제출 코드(nobody)도 runner(root)에 보내지 않으니, 커널이 메모리 부족으로
        // runner를 죽인 것이다. 제출 코드가 메모리를 다 쓴 탓이라 MLE다.
        FakeDockerProcess docker = new FakeDockerProcess(runnerStartedTheFirstTest(), 137);

        JudgeResult result = judge(docker);

        assertThat(result.verdict()).as(result.toString()).isEqualTo(Verdict.MLE);
        assertThat(result.failedCase()).isEqualTo("01");
        assertThat(result.message()).isEqualTo("메모리를 너무 많이 써서 강제로 종료됐어요.");
    }

    private JudgeResult judge(FakeDockerProcess docker) throws IOException {
        ProblemDefinition problem = problem();
        // 정리할 때 부르는 docker rm 대신 아무것도 하지 않는 true 명령을 쓴다.
        DockerCli noDocker = new DockerCli("true");
        try (JudgeSession session = new JudgeSession("judge-test", docker, noDocker, IMAGE,
                new JudgeRequest(problem, "public class Main {}"), SandboxLimits.of(problem))) {
            return session.run();
        }
    }

    private ProblemDefinition problem() throws IOException {
        Path input = Files.writeString(dir.resolve("01.in"), "1 0\n0\n");
        Path output = Files.writeString(dir.resolve("01.out"), "0\n");
        return new ProblemDefinition("sample", "예제", "본문", 2000, 256, List.of(),
                List.of(new TestCase("01", input, output)), "hash");
    }

    private static byte[] hello(int version) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(RunnerProtocol.HELLO);
        out.writeInt(RunnerProtocol.MAGIC);
        out.writeInt(version);
        return bytes.toByteArray();
    }

    /** runner가 인사하고, 컴파일에 성공하고, 01번 테스트를 시작했다는 데까지 보낸 바이트. 그 뒤로는 끊긴다. */
    private static byte[] runnerStartedTheFirstTest() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.write(hello(RunnerProtocol.VERSION));
        out.writeByte(RunnerProtocol.COMPILED);
        out.writeByte(RunnerProtocol.COMPILE_OK);
        out.writeInt(0); // javac 출력 없음
        out.writeByte(RunnerProtocol.STARTED);
        out.writeInt(0);
        return bytes.toByteArray();
    }

    /**
     * stdout으로 정해 둔 바이트를 내보내고 곧바로 끝나는 docker 프로세스. 종료 코드는 exitCode이고,
     * stdin으로 받은 바이트를 모아 둔다.
     */
    private static final class FakeDockerProcess extends Process {

        private final InputStream stdout;
        private final int exitCode;
        private final ByteArrayOutputStream stdin = new ByteArrayOutputStream();

        FakeDockerProcess(byte[] stdout, int exitCode) {
            this.stdout = new ByteArrayInputStream(stdout);
            this.exitCode = exitCode;
        }

        byte[] writtenToStdin() {
            synchronized (stdin) {
                return stdin.toByteArray();
            }
        }

        @Override
        public OutputStream getOutputStream() {
            return new OutputStream() {
                @Override
                public void write(int b) {
                    synchronized (stdin) {
                        stdin.write(b);
                    }
                }
            };
        }

        @Override
        public InputStream getInputStream() {
            return stdout;
        }

        @Override
        public InputStream getErrorStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public int waitFor() {
            return exitCode;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) {
            return true;
        }

        @Override
        public int exitValue() {
            return exitCode;
        }

        @Override
        public void destroy() {
        }
    }
}
