package com.codingbattle.judge.runner;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

/**
 * 채점 컨테이너 안에서 도는 프로그램(runner).
 *
 * <ol>
 *   <li>stdin으로 제출 코드와 테스트 입력을 모두 받아 /tmp/judge에 파일로 풀어 놓는다.</li>
 *   <li>javac로 컴파일한다.</li>
 *   <li>테스트마다 새 JVM을 띄워 실행하고, 결과(종료 코드, 걸린 시간, 출력)를 stdout으로 하나씩 보낸다.</li>
 * </ol>
 *
 * <p>기대 출력은 받지 않는다. 출력이 맞았는지는 호스트(judge-core)가 비교한다. 그래서 제출 코드가 컨테이너를
 * 아무리 뒤져도 정답 파일은 찾을 수 없다.
 *
 * <p>runner는 root로 돌고(특권은 SETUID, SETGID, KILL 셋뿐), 제출 코드는 nobody(65534)로 바꿔서 띄운다.
 * 사용자가 다르면 제출 코드는 runner에 신호를 보내 멈추거나 죽일 수 없고, runner의 stdout에 가짜 결과를 끼워
 * 넣을 수 없고, runner가 만든 파일(다른 테스트의 입력)을 읽을 수 없고, /tmp에 무언가 남겨 다음 테스트로 넘길 수도 없다.
 *
 * <p>주고받는 형식은 README.md의 "프로토콜"에 있고, 호스트 쪽 구현은 judge-core의 RunnerProtocol이다.
 * 한쪽을 바꾸면 다른 쪽도 함께 바꾼다.
 */
public final class JudgeRunner {

    // ---- 프로토콜 상수. judge-core의 RunnerProtocol과 값이 같아야 한다. ----
    static final int MAGIC = 0x4A554447; // "JUDG"
    /**
     * runner의 동작이 바뀌면 올린다. 호스트는 버전이 다른 runner(옛 이미지)에는 제출 코드를 보내지 않는다.
     * 3: 남은 프로세스가 살아 있는지 스레드마다 보고 끝낸다({@link #hasLiveThread}).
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

    // ---- 컨테이너 안의 파일 위치. 쓸 수 있는 곳은 /tmp뿐이고(나머지는 --read-only), 그것도 runner(root)만 쓸 수 있다. ----
    private static final Path WORK_DIR = Path.of("/tmp/judge");
    private static final Path SOURCE_DIR = WORK_DIR.resolve("src");
    private static final Path SOURCE_FILE = SOURCE_DIR.resolve("Main.java");
    private static final Path CLASSES_DIR = WORK_DIR.resolve("classes");
    private static final Path INPUTS_DIR = WORK_DIR.resolve("inputs");
    private static final Path RUN_DIR = WORK_DIR.resolve("run");
    private static final Path MEMORY_EVENTS = Path.of("/sys/fs/cgroup/memory.events");
    private static final Path JAVA_BIN = Path.of(System.getProperty("java.home"), "bin");

    /** 제출 코드를 실행할 사용자와 그룹. 이미지에 원래 있는 nobody(65534)다. */
    private static final String SUBMISSION_USER = "65534";

    // 호스트가 보낸 값이 터무니없으면(형식이 어긋났으면) 받다가 멈추려는 상한이다.
    private static final int MAX_SOURCE_BYTES = 1 << 20;
    private static final int MAX_INPUT_BYTES = 256 << 20;
    private static final int MAX_TESTS = 1000;
    private static final int COMPILE_OUTPUT_LIMIT = 64 * 1024;
    private static final long STREAM_CLOSE_WAIT_MS = 5_000;

    private final DataInputStream in;
    private final DataOutputStream out;

    // 자식 프로세스의 stdout, stderr를 읽는 스레드는 미리 만들어 둔다. 제출 코드가 프로세스 수 제한
    // (--pids-limit, 스레드도 하나로 센다)을 다 써 버리면 그때는 새 스레드를 만들 수 없기 때문이다.
    private final ThreadPoolExecutor readers = new ThreadPoolExecutor(
            2, 2, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
            task -> {
                Thread thread = new Thread(task, "runner-reader");
                thread.setDaemon(true);
                return thread;
            });

    private JudgeRunner(DataInputStream in, DataOutputStream out) {
        this.in = in;
        this.out = out;
        readers.prestartAllCoreThreads();
    }

    public static void main(String[] args) {
        DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(new FileOutputStream(FileDescriptor.out)));
        // 프로토콜은 stdout으로만 나간다. 실수로 System.out에 찍은 글이 섞이지 않게 stderr로 돌려 둔다.
        System.setOut(System.err);
        DataInputStream in = new DataInputStream(new BufferedInputStream(System.in));

        int exitCode = 0;
        try {
            new JudgeRunner(in, out).run();
        } catch (Throwable e) {
            exitCode = 1;
            e.printStackTrace();
            try {
                sendFailure(out, e.toString());
            } catch (IOException ignored) {
                // 호스트가 이미 연결을 끊었다. 더 할 수 있는 일이 없다.
            }
        }
        System.exit(exitCode);
    }

    private void run() throws IOException, InterruptedException {
        // 호스트는 이 인사의 버전을 확인한 뒤에야 요청(제출 코드와 입력)을 보낸다.
        sendHello();
        Request request = readRequest();

        Compilation compilation = compile(request.compileTimeoutMs());
        sendCompiled(compilation);
        if (compilation.status() == COMPILE_OK) {
            // 실패한 테스트가 나와도 멈추지 않는다. 판정은 호스트가 하고, 필요하면 컨테이너를 통째로 끝낸다.
            for (int i = 0; i < request.tests().size(); i++) {
                sendStarted(i);
                sendFinished(i, runTest(request, request.tests().get(i)));
            }
        }
        sendDone();
    }

    // ---------------------------------------------------------------- 요청 받기

    private record Request(int compileTimeoutMs, int timeLimitMs, int heapMb, int stderrTailBytes,
                           List<TestInput> tests) {
    }

    private record TestInput(Path inputFile, int outputLimit) {
    }

    private Request readRequest() throws IOException {
        int magic = in.readInt();
        int version = in.readInt();
        if (magic != MAGIC || version != VERSION) {
            throw new IOException("unknown request: magic=" + Integer.toHexString(magic) + ", version=" + version);
        }
        int compileTimeoutMs = in.readInt();
        int timeLimitMs = in.readInt();
        int heapMb = in.readInt();
        int stderrTailBytes = in.readInt();

        // 폴더와 파일은 모두 runner(root) 것이다. 제출 코드(nobody)는 읽을 수만 있고 고치거나 새로 만들 수 없다.
        Files.createDirectories(SOURCE_DIR);
        Files.createDirectories(CLASSES_DIR);
        Files.createDirectories(RUN_DIR);
        // 테스트 입력 폴더는 runner만 열 수 있다(rwx------). 제출 코드는 runner가 열어서 stdin으로 넘겨준 자기 입력만
        // 읽는다. 다른 테스트의 입력을 미리 읽어 두고 시간을 버는 일을 막는다.
        Files.createDirectory(INPUTS_DIR, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        receiveFile(SOURCE_FILE, MAX_SOURCE_BYTES);

        int testCount = in.readInt();
        if (testCount < 1 || testCount > MAX_TESTS) {
            throw new IOException("test count out of range: " + testCount);
        }
        List<TestInput> tests = new ArrayList<>();
        for (int i = 0; i < testCount; i++) {
            int outputLimit = in.readInt();
            Path inputFile = INPUTS_DIR.resolve(i + ".in");
            receiveFile(inputFile, MAX_INPUT_BYTES);
            tests.add(new TestInput(inputFile, outputLimit));
        }
        return new Request(compileTimeoutMs, timeLimitMs, heapMb, stderrTailBytes, List.copyOf(tests));
    }

    /** 길이(int) 다음에 오는 바이트를 메모리에 다 올리지 않고 파일로 바로 옮긴다. */
    private void receiveFile(Path target, int maxLength) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > maxLength) {
            throw new IOException("block length out of range: " + length);
        }
        byte[] buffer = new byte[64 * 1024];
        try (OutputStream file = Files.newOutputStream(target)) {
            int remaining = length;
            while (remaining > 0) {
                int read = in.read(buffer, 0, Math.min(buffer.length, remaining));
                if (read == -1) {
                    throw new EOFException("request ended in the middle of a block");
                }
                file.write(buffer, 0, read);
                remaining -= read;
            }
        }
    }

    // ---------------------------------------------------------------- 컴파일

    private record Compilation(byte status, String message) {
    }

    /**
     * javac는 runner와 같은 사용자(root)로 돈다. 제출 코드를 읽기만 하고 실행하지는 않기 때문이다(-proc:none으로
     * 애너테이션 프로세서도 끈다). 그 덕에 클래스 파일이 runner 것이 되어, 제출 코드는 클래스 파일을 고쳐서 다음
     * 테스트에 무언가 넘길 수 없다.
     */
    private Compilation compile(int timeoutMs) throws IOException, InterruptedException {
        Process javac = new ProcessBuilder(
                JAVA_BIN.resolve("javac").toString(),
                // javac도 JVM이다. 작은 파일 하나를 컴파일하는 데는 C1 컴파일러만으로 충분하고 더 빨리 뜬다.
                "-J-XX:+UseSerialGC", "-J-XX:TieredStopAtLevel=1", "-J-XX:-UsePerfData",
                "-encoding", "UTF-8",
                "-proc:none",
                "-d", CLASSES_DIR.toString(),
                SOURCE_FILE.toString())
                .directory(WORK_DIR.toFile())
                .redirectErrorStream(true)
                .start();
        // 컴파일 오류는 앞쪽에 나온 것이 가장 쓸모 있다.
        Capture output = new Capture(javac.getInputStream(), COMPILE_OUTPUT_LIMIT, Keep.HEAD);

        boolean finished = javac.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
        killEverythingElse();
        awaitExit(javac);
        String message = new String(output.await(), StandardCharsets.UTF_8)
                .replace(SOURCE_DIR + "/", ""); // "/tmp/judge/src/Main.java:3: error" -> "Main.java:3: error"

        if (!finished) {
            return new Compilation(COMPILE_TIMEOUT, "");
        }
        if (javac.exitValue() != 0) {
            return new Compilation(COMPILE_ERROR, message);
        }
        if (Files.isRegularFile(CLASSES_DIR.resolve("Main.class"))) {
            return new Compilation(COMPILE_OK, "");
        }
        // 컴파일은 됐는데 classes/Main.class가 없다. package 선언이 있으면 클래스 파일이
        // classes/com/example/Main.class처럼 하위 폴더에 생긴다.
        try (Stream<Path> files = Files.walk(CLASSES_DIR)) {
            boolean inSubfolder = files.anyMatch(file ->
                    file.toString().endsWith(".class") && !file.getParent().equals(CLASSES_DIR));
            return new Compilation(inSubfolder ? COMPILE_PACKAGE_DECLARED : COMPILE_NO_MAIN_CLASS, "");
        }
    }

    // ---------------------------------------------------------------- 테스트 실행

    private record TestRun(int exitCode, int timeMs, boolean timedOut, boolean outputLimitExceeded,
                           boolean oomKilled, byte[] stdout, byte[] stderr) {
    }

    private TestRun runTest(Request request, TestInput test) throws IOException, InterruptedException {
        long oomKillsBefore = oomKillCount();
        ProcessBuilder builder = new ProcessBuilder(submissionCommand(request))
                // 작업 폴더는 runner 것인 빈 폴더다. 제출 코드는 여기에도 파일을 만들 수 없다.
                .directory(RUN_DIR.toFile())
                // 입력 파일은 runner가 열어서 stdin으로 넘긴다. 그래서 제출 코드는 입력 폴더를 열 권한이 없어도 된다.
                .redirectInput(test.inputFile().toFile());

        long startedAt = System.nanoTime();
        Process process = builder.start();
        Capture stdout = new Capture(process.getInputStream(), test.outputLimit(), Keep.HEAD_THEN_STOP);
        Capture stderr = new Capture(process.getErrorStream(), request.stderrTailBytes(), Keep.TAIL);

        boolean exited = process.waitFor(request.timeLimitMs(), TimeUnit.MILLISECONDS);
        int timeMs = (int) TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
        // 시간 안에 끝났더라도 제출 코드가 띄워 둔 다른 프로세스가 남아 있을 수 있다. 모두 끝낸다.
        killEverythingElse();
        awaitExit(process);
        byte[] output = stdout.await();
        byte[] errors = stderr.await();
        boolean oomKilled = oomKillsBefore >= 0 && oomKillCount() > oomKillsBefore;

        return new TestRun(process.exitValue(), timeMs, !exited, stdout.overflowed(), oomKilled,
                stdout.overflowed() ? new byte[0] : output, errors);
    }

    /**
     * 제출 코드를 실행하는 명령. 앞의 세 프로그램은 설정을 하나씩 바꾸고 다음 프로그램으로 자기 자신을 바꾼다(exec).
     * 그래서 프로세스는 하나이고, 마지막에는 java가 된다.
     */
    private static List<String> submissionCommand(Request request) {
        return List.of(
                // 1. 사용자를 root에서 nobody로 바꾼다. 이때 특권(capabilities)도 모두 사라지고, 컨테이너의
                //    no-new-privileges 설정 때문에 다시 얻을 수도 없다.
                "/usr/bin/setpriv", "--reuid=" + SUBMISSION_USER, "--regid=" + SUBMISSION_USER, "--clear-groups", "--",
                // 2. 메모리가 모자라 커널(OOM killer)이 하나를 골라 죽여야 할 때 runner 대신 제출 코드 쪽이 죽게 한다.
                //    점수를 올리는 것은 nobody도 할 수 있고, 제출 코드가 띄우는 프로세스도 이 값을 물려받는다.
                "/usr/bin/choom", "-n", "1000", "--",
                // 3. CPU 우선순위를 가장 낮게(19) 둔다. CPU가 한 개뿐이라 fork bomb이 프로세스를 잔뜩 띄우면 runner가
                //    CPU를 못 받아 시간 제한을 제때 걸지 못하기 때문이다. 혼자 돌 때는 CPU를 다 쓰므로 시간은 그대로다.
                "/usr/bin/nice", "-n", "19",
                JAVA_BIN.resolve("java").toString(),
                "-Xmx" + request.heapMb() + "m",
                // DFS처럼 재귀가 깊은 풀이를 위해 스레드 스택을 16MB로 키운다. 잰 값(인자 둘인 재귀): 기본값은 약 3만 번,
                // 16MB는 약 26만 번에서 StackOverflowError가 난다. 더 키우지 않는 이유: 무한 재귀가 스택을 다 채우고
                // 예외가 수십만 프레임을 거슬러 올라가는 동안 JIT 쪽 메모리가 크게 늘어난다. 16MB에서는 JVM 전체가 약
                // 145MB로 일정했지만 32MB는 137~247MB, 64MB는 459MB까지 들쭉날쭉해서 같은 코드가 RE와 MLE를 오갔다.
                "-Xss16m",
                "-XX:+UseSerialGC",
                // 힙이 모자라면 catch로 버티지 못하게 바로 끝낸다(종료 코드 3). 그래야 MLE로 판정할 수 있다.
                "-XX:+ExitOnOutOfMemoryError",
                // JVM 자체의 메시지("Terminating due to java.lang.OutOfMemoryError ...")는 원래 stdout으로 나온다.
                // 제출 코드의 출력에 섞이지 않게 stderr로 보낸다.
                "-XX:+DisplayVMOutputToStderr",
                // nobody는 /tmp에 쓸 수 없으니 JVM 성능 통계 파일(/tmp/hsperfdata_*)도 만들지 않게 한다.
                "-XX:-UsePerfData",
                "-cp", CLASSES_DIR.toString(),
                "Main");
    }

    /** 이 컨테이너(cgroup)에서 OOM killer가 프로세스를 죽인 횟수. 읽을 수 없으면 -1. */
    private static long oomKillCount() {
        try {
            for (String line : Files.readAllLines(MEMORY_EVENTS)) {
                if (line.startsWith("oom_kill ")) {
                    return Long.parseLong(line.substring("oom_kill ".length()).trim());
                }
            }
        } catch (IOException | NumberFormatException e) {
            // cgroup v1이거나 파일을 볼 수 없는 환경이다.
        }
        return -1;
    }

    /**
     * runner와 1번 프로세스(--init 옵션이 넣는 tini)를 뺀 컨테이너 안의 모든 프로세스를 강제로 끝낸다.
     * 제출 코드가 띄운 자식, 손자 프로세스까지 한 번에 정리하려는 것이다. 부모가 먼저 죽은 손자는 tini의
     * 자식으로 옮겨 가서 프로세스 트리를 따라가서는 찾을 수 없다. 컨테이너마다 PID 네임스페이스가 따로라서
     * 다른 컨테이너나 호스트의 프로세스는 보이지 않는다. 다른 사용자(nobody)의 프로세스를 죽이려면 KILL 특권이
     * 있어야 해서 컨테이너에 --cap-add KILL을 준다. 살아 있는지는 스레드마다 본다({@link #hasLiveThread}).
     */
    private static synchronized void killEverythingElse() {
        long self = ProcessHandle.current().pid();
        for (int round = 0; round < 200; round++) {
            List<ProcessHandle> others = ProcessHandle.allProcesses()
                    .filter(process -> process.pid() != self && process.pid() != 1)
                    .filter(process -> hasLiveThread(process.pid()))
                    .toList();
            if (others.isEmpty()) {
                return;
            }
            // fork bomb은 죽이는 사이에도 새 프로세스를 만든다. 다 사라질 때까지 여러 번 돈다.
            // destroyForcibly는 프로세스(스레드 그룹)에 SIGKILL을 보내서, 그 프로세스의 스레드가 모두 함께 끝난다.
            others.forEach(ProcessHandle::destroyForcibly);
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        System.err.println("some processes survived the cleanup");
    }

    /**
     * 프로세스에 아직 끝나지 않은 스레드가 하나라도 있으면 true. 스레드가 모두 끝났는데 부모가 아직 거두지 않은
     * 프로세스(좀비)는 죽일 필요가 없다.
     *
     * <p>{@code /proc/<pid>/stat} 하나만 보면 안 된다. 거기 나오는 상태는 프로세스 전체가 아니라 첫 스레드(스레드
     * 그룹 리더)의 것이라서, 첫 스레드만 끝내고(exit) 다른 스레드로 계속 도는 프로세스도 좀비(Z)로 보인다. 예전에는
     * 그런 프로세스를 건너뛰었다. 그러자 제출 코드가 네이티브 코드로 그런 프로세스를 만들어 테스트의 stdout을 쥔 채
     * 남겨 두고, 시간을 잰 뒤에 답을 쓰거나 다음 테스트까지 살아남았다(MaliciousSubmissionJudgeTest). 그래서
     * 스레드마다 {@code /proc/<pid>/task/<tid>/stat}을 본다.
     */
    private static boolean hasLiveThread(long pid) {
        try (Stream<Path> threads = Files.list(Path.of("/proc", Long.toString(pid), "task"))) {
            return threads.anyMatch(thread -> !isZombie(thread.resolve("stat")));
        } catch (IOException | UncheckedIOException e) {
            return false; // 그 사이에 프로세스가 사라졌다
        }
    }

    /** 스레드 하나가 이미 끝났으면 true. Z는 끝났지만 아직 거두지 않은 것, X는 사라지는 중인 것이다. */
    private static boolean isZombie(Path statFile) {
        try {
            String stat = Files.readString(statFile);
            // 형식: "번호 (실행 파일 이름) 상태 ...". 이름에 공백이나 괄호가 있을 수 있어 마지막 ')'를 찾는다.
            int nameEnd = stat.lastIndexOf(')');
            char state = nameEnd >= 0 && nameEnd + 2 < stat.length() ? stat.charAt(nameEnd + 2) : '?';
            return state == 'Z' || state == 'X';
        } catch (IOException e) {
            return true; // 그 사이에 사라졌다
        }
    }

    private static void awaitExit(Process process) throws InterruptedException {
        if (!process.waitFor(STREAM_CLOSE_WAIT_MS, TimeUnit.MILLISECONDS)) {
            throw new IllegalStateException("process " + process.pid() + " did not exit after being killed");
        }
    }

    /** 출력 스트림에서 어느 부분을 남길지. */
    private enum Keep {
        /** 앞에서부터 limit 바이트. */
        HEAD,
        /** 앞에서부터 limit 바이트. 넘치는 순간 프로세스를 모두 끝낸다(끝없이 출력하는 제출 코드의 stdout). */
        HEAD_THEN_STOP,
        /**
         * 마지막 limit 바이트. 프로그램이 왜 끝났는지(잡히지 않은 예외, 메모리 부족으로 끝날 때 JVM이 찍는 줄)는
         * stderr의 맨 끝에 나온다. 앞쪽만 남기면 디버그 출력이 길 때 그 줄이 잘려 MLE가 RE로 판정된다.
         */
        TAIL
    }

    /**
     * 스트림을 끝까지 읽되 일부만 남긴다. 끝까지 읽어야(버려야) 자식 프로세스가 가득 찬 파이프에 막혀 멈추지 않는다.
     */
    private final class Capture {

        private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
        private final int limit;
        private final Keep keep;
        private final Future<?> task;
        private volatile boolean overflowed;

        Capture(InputStream stream, int limit, Keep keep) {
            this.limit = limit;
            this.keep = keep;
            this.task = readers.submit(() -> {
                drain(stream);
                return null;
            });
        }

        private void drain(InputStream stream) throws IOException {
            byte[] buffer = new byte[64 * 1024];
            try (stream) {
                int read;
                while ((read = stream.read(buffer)) != -1) {
                    if (keep == Keep.TAIL) {
                        keepTail(buffer, read);
                    } else {
                        keepHead(buffer, read);
                    }
                }
            }
        }

        private void keepHead(byte[] buffer, int read) {
            int room = limit - kept.size();
            if (read <= room) {
                kept.write(buffer, 0, read);
            } else if (!overflowed) {
                kept.write(buffer, 0, room);
                overflowed = true;
                if (keep == Keep.HEAD_THEN_STOP) {
                    killEverythingElse();
                }
            }
        }

        /** 모아 둔 것이 limit의 두 배를 넘으면 마지막 limit 바이트만 남기고 앞을 버린다. 메모리는 그 이상 쓰지 않는다. */
        private void keepTail(byte[] buffer, int read) {
            kept.write(buffer, 0, read);
            if (kept.size() > 2 * limit) {
                byte[] all = kept.toByteArray();
                kept.reset();
                kept.write(all, all.length - limit, limit);
            }
        }

        boolean overflowed() {
            return overflowed;
        }

        byte[] await() throws InterruptedException {
            try {
                task.get(STREAM_CLOSE_WAIT_MS, TimeUnit.MILLISECONDS);
            } catch (ExecutionException e) {
                throw new IllegalStateException("reading a process stream failed", e.getCause());
            } catch (TimeoutException e) {
                throw new IllegalStateException("a process stream stayed open after every process was killed");
            }
            byte[] all = kept.toByteArray();
            if (keep == Keep.TAIL && all.length > limit) {
                return Arrays.copyOfRange(all, all.length - limit, all.length);
            }
            return all;
        }
    }

    // ---------------------------------------------------------------- 결과 보내기

    private void sendHello() throws IOException {
        out.writeByte(HELLO);
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.flush();
    }

    private void sendCompiled(Compilation compilation) throws IOException {
        out.writeByte(COMPILED);
        out.writeByte(compilation.status());
        writeBlock(out, compilation.message().getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private void sendStarted(int index) throws IOException {
        out.writeByte(STARTED);
        out.writeInt(index);
        out.flush();
    }

    private void sendFinished(int index, TestRun run) throws IOException {
        out.writeByte(FINISHED);
        out.writeInt(index);
        out.writeInt(run.exitCode());
        out.writeInt(run.timeMs());
        out.writeBoolean(run.timedOut());
        out.writeBoolean(run.outputLimitExceeded());
        out.writeBoolean(run.oomKilled());
        writeBlock(out, run.stdout());
        writeBlock(out, run.stderr());
        out.flush();
    }

    private void sendDone() throws IOException {
        out.writeByte(DONE);
        out.flush();
    }

    private static void sendFailure(DataOutputStream out, String message) throws IOException {
        out.writeByte(FAILURE);
        writeBlock(out, message.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static void writeBlock(DataOutputStream out, byte[] bytes) throws IOException {
        out.writeInt(bytes.length);
        out.write(bytes);
    }
}
