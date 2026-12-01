package com.codingbattle.judge;

import com.codingbattle.common.problem.TestCase;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * 채점 컨테이너 안의 runner(judge-images/java/runner/JudgeRunner.java)와 주고받는 바이트 형식.
 *
 * <p>숫자는 모두 {@link DataOutputStream} 형식(빅 엔디언)이고, "블록"은 길이(int) 뒤에 그만큼의 바이트가 오는 것이다.
 * 자세한 표는 judge-images/java/README.md의 "프로토콜"에 있다. 이 클래스와 JudgeRunner의 상수는 값이 같아야 한다.
 *
 * <pre>
 * runner → 호스트 (stdout), 기록마다 앞에 종류 한 바이트
 *   'H' int MAGIC, int VERSION                       runner가 떴다. 호스트는 버전이 맞을 때만 요청을 보낸다
 *   'C' byte 컴파일 결과, 블록 javac 출력              컴파일이 끝났다
 *   'S' int 테스트 번호                               테스트 하나를 시작한다
 *   'F' int 테스트 번호, int 종료 코드, int 걸린 시간(ms),
 *       bool 시간 초과, bool 출력 초과, bool OOM으로 죽음, 블록 stdout, 블록 stderr의 끝부분
 *   'D'                                              모두 끝났다
 *   'X' 블록 메시지                                    runner 자체가 실패했다
 *
 * 호스트 → runner (stdin), 'H'를 받은 뒤에
 *   int MAGIC, int VERSION, int 컴파일 제한(ms), int 실행 제한(ms), int 힙(MB), int stderr를 남길 바이트 수
 *   블록 소스 코드(UTF-8)
 *   int 테스트 수, 테스트마다 { int stdout 상한(bytes), 블록 입력 }
 * </pre>
 *
 * <p>기대 출력은 이 형식 어디에도 없다. 컨테이너에는 입력만 들어가고, 비교는 호스트가 한다.
 */
final class RunnerProtocol {

    static final int MAGIC = 0x4A554447; // "JUDG"
    /**
     * runner의 동작이 바뀌면 JudgeRunner와 함께 올린다. 2: 제출 코드를 nobody로 바꿔서 실행하고 stderr는 끝부분을 남긴다.
     * 3: 테스트가 끝날 때 남은 프로세스가 살아 있는지 스레드마다 보고 끝낸다. 옛 이미지의 runner는 제출 코드를 root로
     * 실행할 수 있거나(1), 첫 스레드만 끝낸 프로세스를 남겨 둬 시간 제한을 피하게 한다(2). 그래서 버전이 다르면 제출
     * 코드를 보내지 않는다.
     */
    static final int VERSION = 3;

    static final byte HELLO = 'H';
    static final byte COMPILED = 'C';
    static final byte STARTED = 'S';
    static final byte FINISHED = 'F';
    static final byte DONE = 'D';
    static final byte FAILURE = 'X';

    static final byte COMPILE_OK = 0;
    static final byte COMPILE_ERROR = 1;
    static final byte COMPILE_TIMEOUT = 2;
    static final byte COMPILE_PACKAGE_DECLARED = 3;
    static final byte COMPILE_NO_MAIN_CLASS = 4;

    /**
     * runner가 보내는 javac 출력('C')과 실패 메시지('X')를 읽을 때의 상한. runner는 javac 출력을 64KB에서 자른다.
     * 실패 메시지는 자르지 않지만 예외 한 줄이라 이보다 훨씬 짧다.
     */
    static final int MAX_MESSAGE_BYTES = 64 * 1024;
    /** runner가 받아 주는 소스 코드의 최대 크기(UTF-8). JudgeRunner의 MAX_SOURCE_BYTES와 같다. */
    static final int MAX_SOURCE_BYTES = 1024 * 1024;

    private RunnerProtocol() {
    }

    /** 컨테이너의 stdin에 요청 전체를 쓴다. 입력 파일은 하나씩 읽어 보내서 한꺼번에 메모리에 올리지 않는다. */
    static void writeRequest(OutputStream stdin, String sourceCode, List<TestCase> testCases, SandboxLimits limits)
            throws IOException {
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stdin, 64 * 1024));
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeInt(limits.compileTimeoutMs());
        out.writeInt(limits.timeLimitMs());
        out.writeInt(limits.heapMb());
        out.writeInt(SandboxLimits.STDERR_TAIL_BYTES);
        writeBlock(out, sourceCode.getBytes(StandardCharsets.UTF_8));
        out.writeInt(testCases.size());
        for (int i = 0; i < testCases.size(); i++) {
            out.writeInt(limits.outputLimitBytes(i));
            writeBlock(out, Files.readAllBytes(testCases.get(i).input()));
        }
        out.flush();
    }

    private static void writeBlock(DataOutputStream out, byte[] bytes) throws IOException {
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    /** 'C' 기록. */
    record Compiled(byte status, String message) {
    }

    /**
     * 'F' 기록. 테스트 하나를 실행한 결과 그대로이고, 판정은 {@link TestCaseJudge}가 한다.
     * stderr는 끝부분({@link SandboxLimits#STDERR_TAIL_BYTES})만 온다.
     */
    record TestRunReport(int exitCode, int timeMs, boolean timedOut, boolean outputLimitExceeded,
                         boolean oomKilled, byte[] stdout, byte[] stderr) {
    }

    /** 형식에 맞지 않는 바이트가 왔다. 채점기 쪽 문제(SYSTEM_ERROR)로 다룬다. */
    static final class ProtocolException extends IOException {

        ProtocolException(String message) {
            super(message);
        }
    }

    /**
     * runner가 보내는 기록을 차례로 읽는다. 기대한 기록이 아니면 {@link ProtocolException}을,
     * 컨테이너가 중간에 끝나 스트림이 끊기면 {@link java.io.EOFException}을 던진다.
     *
     * <p>길이 값을 믿고 그대로 배열을 만들면 깨진 값 하나로 메모리가 바닥날 수 있어서, 블록마다 상한을 두고 검사한다.
     */
    static final class RecordReader {

        private final DataInputStream in;

        RecordReader(InputStream stdout) {
            this.in = new DataInputStream(new BufferedInputStream(stdout, 64 * 1024));
        }

        /** 'H' 기록을 읽고 runner의 프로토콜 버전을 돌려준다. 버전이 맞는지는 부른 쪽이 본다. */
        int readHello() throws IOException {
            expectType(HELLO);
            int magic = in.readInt();
            int version = in.readInt();
            if (magic != MAGIC) {
                throw new ProtocolException("unexpected runner: magic=" + Integer.toHexString(magic));
            }
            return version;
        }

        Compiled readCompiled() throws IOException {
            expectType(COMPILED);
            byte status = in.readByte();
            String message = new String(readBlock(MAX_MESSAGE_BYTES), StandardCharsets.UTF_8);
            return new Compiled(status, message);
        }

        void expectStarted(int index) throws IOException {
            expectType(STARTED);
            expectIndex(index);
        }

        TestRunReport readFinished(int index, int outputLimitBytes) throws IOException {
            expectType(FINISHED);
            expectIndex(index);
            int exitCode = in.readInt();
            int timeMs = in.readInt();
            boolean timedOut = in.readBoolean();
            boolean outputLimitExceeded = in.readBoolean();
            boolean oomKilled = in.readBoolean();
            byte[] stdout = readBlock(outputLimitBytes);
            byte[] stderr = readBlock(SandboxLimits.STDERR_TAIL_BYTES);
            return new TestRunReport(exitCode, timeMs, timedOut, outputLimitExceeded, oomKilled, stdout, stderr);
        }

        void expectDone() throws IOException {
            expectType(DONE);
        }

        private void expectType(byte expected) throws IOException {
            byte type = in.readByte();
            if (type == FAILURE) {
                String message = new String(readBlock(MAX_MESSAGE_BYTES), StandardCharsets.UTF_8);
                throw new ProtocolException("runner failed: " + message);
            }
            if (type != expected) {
                throw new ProtocolException("expected record '" + (char) expected + "' but got " + describe(type));
            }
        }

        private void expectIndex(int expected) throws IOException {
            int index = in.readInt();
            if (index != expected) {
                throw new ProtocolException("expected test #" + expected + " but got #" + index);
            }
        }

        private byte[] readBlock(int maxLength) throws IOException {
            int length = in.readInt();
            if (length < 0 || length > maxLength) {
                throw new ProtocolException("block length " + length + " is outside 0.." + maxLength);
            }
            byte[] bytes = new byte[length];
            in.readFully(bytes);
            return bytes;
        }

        private static String describe(byte type) {
            return type >= 0x20 && type < 0x7f ? "'" + (char) type + "'" : "byte " + (type & 0xff);
        }
    }
}
