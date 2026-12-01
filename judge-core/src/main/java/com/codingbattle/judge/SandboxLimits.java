package com.codingbattle.judge;

import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.TestCase;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 채점 컨테이너 하나에 거는 제한. 문제의 시간·메모리 제한과 테스트 파일 크기로 정한다.
 *
 * <p>메모리는 세 겹으로 막는다.
 * <ol>
 *   <li>제출 코드 JVM의 힙: {@code -Xmx(memoryMb - 64)}. 넘치면 "Java heap space"로 끝나고 MLE가 된다.
 *       64MB는 힙 말고 JVM이 따로 쓰는 몫(메타스페이스, JIT 코드 캐시, 스레드 스택 등)이다.</li>
 *   <li>컨테이너 전체: {@code --memory = memoryMb + 128 + 입력 크기}. 128MB는 runner JVM(RSS 약 70MB,
 *       공유 라이브러리 포함)과, 제출 코드 JVM의 힙 밖 메모리가 64MB를 조금 넘는 경우를 위한 여유다. javac는 제출
 *       코드보다 먼저 끝나므로 따로 더하지 않는다. /tmp는 메모리 위의 파일 시스템(tmpfs)이라 runner가 풀어 놓은
 *       입력 파일도 메모리로 세어진다. 그래서 입력 크기만큼 더한다.</li>
 *   <li>{@code --memory-swap}을 {@code --memory}와 같게 해서 스왑으로 버티지 못하게 한다.</li>
 * </ol>
 *
 * @param timeLimitMs      테스트 하나의 실행 시간 제한(문제의 timeLimitMs)
 * @param compileTimeoutMs javac에 주는 시간
 * @param heapMb           제출 코드 JVM의 -Xmx
 * @param memoryMb         docker --memory, --memory-swap
 * @param tmpfsMb          /tmp의 크기
 * @param outputLimits     테스트마다 받아 줄 stdout의 최대 바이트 수
 * @param deadlineMs       컨테이너 하나가 살아 있을 수 있는 최대 시간. runner가 멈추는 경우를 대비한 안전장치다
 */
record SandboxLimits(
        int timeLimitMs,
        int compileTimeoutMs,
        int heapMb,
        int memoryMb,
        int tmpfsMb,
        List<Integer> outputLimits,
        long deadlineMs) {

    static final int COMPILE_TIMEOUT_MS = 10_000;
    static final int JVM_NON_HEAP_MB = 64;
    static final int MIN_HEAP_MB = 16;
    static final int RUNNER_OVERHEAD_MB = 128;
    /** 입력 파일 말고 /tmp에 더 둘 자리: 소스와 클래스 파일. 제출 코드는 /tmp에 쓸 수 없다. */
    static final int TMPFS_SPARE_MB = 64;
    static final int PER_TEST_SLACK_MS = 1_000;
    static final int DEADLINE_MARGIN_MS = 10_000;
    static final int MIN_OUTPUT_LIMIT_BYTES = 1024 * 1024;
    static final int OUTPUT_LIMIT_SLACK_BYTES = 64 * 1024;
    /**
     * 테스트마다 남길 stderr의 끝부분 크기. 판정에 쓰는 줄(잡히지 않은 예외, 메모리 부족)은 stderr 맨 끝에 나온다.
     * 깊은 재귀의 StackOverflowError는 스택 트레이스가 1024줄(약 30KB)이라, 그 첫 줄까지 들어오도록 64KB로 둔다.
     */
    static final int STDERR_TAIL_BYTES = 64 * 1024;
    /**
     * 컨테이너 안의 프로세스와 스레드 수 상한(스레드도 하나로 센다). 평소에는 tini 1 + runner JVM 약 16 +
     * 제출 코드 JVM 약 13, 모두 30개쯤 쓴다(javac는 제출 코드보다 먼저 끝난다). 64면 제출 코드가 스레드를
     * 30개 남짓 더 만들 수 있고, fork bomb은 JVM을 두 개쯤 더 띄우고 막힌다. 128로 두면 JVM 여섯 개가
     * 메모리를 거의 다 채워 컨테이너가 수 초 동안 버벅였다.
     */
    static final int PIDS_LIMIT = 64;

    SandboxLimits {
        outputLimits = List.copyOf(outputLimits);
    }

    static SandboxLimits of(ProblemDefinition problem) throws IOException {
        long inputBytes = 0;
        List<Integer> outputLimits = new ArrayList<>();
        for (TestCase testCase : problem.testCases()) {
            inputBytes += Files.size(testCase.input());
            outputLimits.add(outputLimitFor(Files.size(testCase.output())));
        }
        int inputMb = (int) Math.ceilDiv(inputBytes, 1024 * 1024);

        int heapMb = Math.max(problem.memoryMb() - JVM_NON_HEAP_MB, MIN_HEAP_MB);
        int memoryMb = problem.memoryMb() + RUNNER_OVERHEAD_MB + inputMb;
        int tmpfsMb = inputMb + TMPFS_SPARE_MB;
        long deadlineMs = COMPILE_TIMEOUT_MS
                + (long) problem.testCases().size() * (problem.timeLimitMs() + PER_TEST_SLACK_MS)
                + DEADLINE_MARGIN_MS;
        return new SandboxLimits(problem.timeLimitMs(), COMPILE_TIMEOUT_MS, heapMb, memoryMb, tmpfsMb,
                outputLimits, deadlineMs);
    }

    /** 기대 출력의 두 배에 64KB를 더한 만큼, 적어도 1MB까지는 받아 준다. 그보다 많으면 틀린 답으로 본다. */
    static int outputLimitFor(long expectedOutputBytes) {
        long limit = Math.max(2 * expectedOutputBytes + OUTPUT_LIMIT_SLACK_BYTES, MIN_OUTPUT_LIMIT_BYTES);
        return (int) Math.min(limit, Integer.MAX_VALUE - 8);
    }

    int outputLimitBytes(int testIndex) {
        return outputLimits.get(testIndex);
    }
}
