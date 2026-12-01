package com.codingbattle.judge;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.TestCase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SandboxLimitsTest {

    @TempDir
    Path dir;

    @Test
    void limitsFollowTheProblemAndTheSizeOfTheTestFiles() throws IOException {
        // 입력 3MB(1.5MB 둘), 기대 출력 2바이트와 1MB
        TestCase small = testCase("01", 1_500_000, 2);
        TestCase large = testCase("02", 1_500_000, 1_000_000);
        ProblemDefinition problem = problem(2000, 256, List.of(small, large));

        SandboxLimits limits = SandboxLimits.of(problem);

        assertThat(limits.timeLimitMs()).isEqualTo(2000);
        assertThat(limits.heapMb()).isEqualTo(256 - 64);
        // 문제의 메모리 + runner 몫 128MB + /tmp에 풀어 놓는 입력 3MB
        assertThat(limits.memoryMb()).isEqualTo(256 + 128 + 3);
        assertThat(limits.tmpfsMb()).isEqualTo(3 + 64);
        // 기대 출력의 두 배 + 64KB, 적어도 1MB
        assertThat(limits.outputLimitBytes(0)).isEqualTo(1024 * 1024);
        assertThat(limits.outputLimitBytes(1)).isEqualTo(2 * 1_000_000 + 64 * 1024);
        // 컴파일 10초 + 테스트마다 (2초 + 1초) + 여유 10초
        assertThat(limits.deadlineMs()).isEqualTo(10_000 + 2 * (2000 + 1000) + 10_000);
    }

    @Test
    void heapNeverGoesBelowSixteenMegabytes() throws IOException {
        ProblemDefinition problem = problem(1000, 32, List.of(testCase("01", 10, 10)));

        assertThat(SandboxLimits.of(problem).heapMb()).isEqualTo(16);
    }

    private TestCase testCase(String name, int inputBytes, int outputBytes) throws IOException {
        Path input = Files.write(dir.resolve(name + ".in"), new byte[inputBytes]);
        Path output = Files.write(dir.resolve(name + ".out"), new byte[outputBytes]);
        return new TestCase(name, input, output);
    }

    private static ProblemDefinition problem(int timeLimitMs, int memoryMb, List<TestCase> testCases) {
        return new ProblemDefinition("sample", "예제", "본문", timeLimitMs, memoryMb, List.of(), testCases, "hash");
    }
}
