package com.codingbattle.judge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.TestCase;
import com.codingbattle.judge.RunnerProtocol.Compiled;
import com.codingbattle.judge.RunnerProtocol.ProtocolException;
import com.codingbattle.judge.RunnerProtocol.RecordReader;
import com.codingbattle.judge.RunnerProtocol.TestRunReport;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** runner와 주고받는 바이트 형식. 진짜 runner 없이 바이트를 직접 만들어 확인한다. */
class RunnerProtocolTest {

    @TempDir
    Path dir;

    @Test
    void readsTheRecordsOfAPassingRun() throws IOException {
        RecordReader reader = reader(out -> {
            writeHello(out);
            out.writeByte('C');
            out.writeByte(RunnerProtocol.COMPILE_OK);
            writeBlock(out, "");
            out.writeByte('S');
            out.writeInt(0);
            out.writeByte('F');
            out.writeInt(0);       // 테스트 번호
            out.writeInt(0);       // 종료 코드
            out.writeInt(42);      // 걸린 시간
            out.writeBoolean(false);
            out.writeBoolean(false);
            out.writeBoolean(false);
            writeBlock(out, "3\n");
            writeBlock(out, "");
            out.writeByte('D');
        });

        assertThat(reader.readHello()).isEqualTo(RunnerProtocol.VERSION);
        assertThat(reader.readCompiled()).isEqualTo(new Compiled(RunnerProtocol.COMPILE_OK, ""));
        reader.expectStarted(0);
        TestRunReport report = reader.readFinished(0, 1024);
        assertThat(report.exitCode()).isZero();
        assertThat(report.timeMs()).isEqualTo(42);
        assertThat(new String(report.stdout(), StandardCharsets.UTF_8)).isEqualTo("3\n");
        reader.expectDone();
    }

    @Test
    void outputThatIsNotFromTheRunnerIsAProtocolError() {
        RecordReader reader = reader(out -> out.write("|  Welcome to JShell".getBytes(StandardCharsets.UTF_8)));

        assertThatThrownBy(reader::readHello).isInstanceOf(ProtocolException.class).hasMessageContaining("'|'");
    }

    @Test
    void helloTellsTheRunnerVersionSoThatAnOldImageCanBeRejected() throws IOException {
        // 옛 이미지의 runner(버전 1)도 인사는 같은 형식으로 한다. 버전을 보고 거절하는 것은 JudgeSession이다.
        RecordReader reader = reader(out -> {
            out.writeByte('H');
            out.writeInt(RunnerProtocol.MAGIC);
            out.writeInt(1);
        });

        assertThat(reader.readHello()).isEqualTo(1).isNotEqualTo(RunnerProtocol.VERSION);
    }

    @Test
    void blockLongerThanItsLimitIsRejectedBeforeAllocatingIt() throws IOException {
        RecordReader reader = reader(out -> {
            out.writeByte('F');
            out.writeInt(0);
            out.writeInt(0);
            out.writeInt(10);
            out.writeBoolean(false);
            out.writeBoolean(false);
            out.writeBoolean(false);
            out.writeInt(Integer.MAX_VALUE); // stdout이 2GB라고 주장한다
        });

        assertThatThrownBy(() -> reader.readFinished(0, 1024))
                .isInstanceOf(ProtocolException.class)
                .hasMessageContaining("outside 0..1024");
    }

    @Test
    void recordForAnotherTestIsAProtocolError() {
        RecordReader reader = reader(out -> {
            out.writeByte('S');
            out.writeInt(3);
        });

        assertThatThrownBy(() -> reader.expectStarted(0)).isInstanceOf(ProtocolException.class);
    }

    @Test
    void runnerFailureIsReportedWithItsMessage() {
        RecordReader reader = reader(out -> {
            out.writeByte('X');
            writeBlock(out, "java.io.EOFException: request ended in the middle of a block");
        });

        assertThatThrownBy(reader::readHello)
                .isInstanceOf(ProtocolException.class)
                .hasMessageContaining("request ended in the middle of a block");
    }

    @Test
    void endOfStreamIsAnEofException() {
        RecordReader reader = reader(out -> writeHello(out));

        assertThatThrownBy(() -> {
            reader.readHello();
            reader.readCompiled();
        }).isInstanceOf(EOFException.class);
    }

    @Test
    void requestCarriesTheSourceAndInputsButNeverTheExpectedOutputs() throws IOException {
        Path input = Files.writeString(dir.resolve("01.in"), "5 6\n1 5 3 3 5\n");
        Path output = Files.writeString(dir.resolve("01.out"), "EXPECTED-ANSWER-3\n");
        List<TestCase> testCases = List.of(new TestCase("01", input, output));
        ProblemDefinition problem = new ProblemDefinition("sample", "예제", "본문", 2000, 256, List.of(), testCases, "h");
        SandboxLimits limits = SandboxLimits.of(problem);

        ByteArrayOutputStream stdin = new ByteArrayOutputStream();
        RunnerProtocol.writeRequest(stdin, "public class Main {}", testCases, limits);

        byte[] request = stdin.toByteArray();
        assertThat(new String(request, StandardCharsets.ISO_8859_1)).doesNotContain("EXPECTED-ANSWER");
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(request));
        assertThat(in.readInt()).isEqualTo(RunnerProtocol.MAGIC);
        assertThat(in.readInt()).isEqualTo(RunnerProtocol.VERSION);
        assertThat(in.readInt()).isEqualTo(limits.compileTimeoutMs());
        assertThat(in.readInt()).isEqualTo(2000);
        assertThat(in.readInt()).isEqualTo(256 - 64);
        assertThat(in.readInt()).isEqualTo(SandboxLimits.STDERR_TAIL_BYTES);
        assertThat(readBlock(in)).isEqualTo("public class Main {}");
        assertThat(in.readInt()).isEqualTo(1);
        assertThat(in.readInt()).isEqualTo(limits.outputLimitBytes(0));
        assertThat(readBlock(in)).isEqualTo("5 6\n1 5 3 3 5\n");
        assertThat(in.read()).isEqualTo(-1);
    }

    private interface Writer {
        void write(DataOutputStream out) throws IOException;
    }

    private static RecordReader reader(Writer writer) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            writer.write(out);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return new RecordReader(new ByteArrayInputStream(bytes.toByteArray()));
    }

    private static void writeHello(DataOutputStream out) throws IOException {
        out.writeByte('H');
        out.writeInt(RunnerProtocol.MAGIC);
        out.writeInt(RunnerProtocol.VERSION);
    }

    private static void writeBlock(DataOutputStream out, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readBlock(DataInputStream in) throws IOException {
        byte[] bytes = new byte[in.readInt()];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
