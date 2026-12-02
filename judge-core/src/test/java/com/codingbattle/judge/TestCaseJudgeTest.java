package com.codingbattle.judge;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.common.judge.Verdict;
import com.codingbattle.judge.RunnerProtocol.TestRunReport;
import com.codingbattle.judge.TestCaseJudge.Outcome;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** runner가 보낸 실행 결과 하나를 판정으로 바꾸는 규칙. Docker 없이 돈다. */
class TestCaseJudgeTest {

    private static final byte[] EXPECTED = "3\n".getBytes(StandardCharsets.UTF_8);
    private static final int TIME_LIMIT_MS = 2000;

    @Test
    void matchingOutputWithExitCodeZeroPasses() {
        assertThat(judge(report(0, "3\r\n", ""))).isEqualTo(Outcome.PASSED);
    }

    @Test
    void differentOutputIsWrongAnswerWithoutMessage() {
        assertThat(judge(report(0, "4\n", ""))).isEqualTo(new Outcome(Verdict.WA, null));
    }

    @Test
    void limitsCheckedByTheRunnerComeBeforeTheOutput() {
        TestRunReport timedOut = new TestRunReport(137, 2003, true, false, false, new byte[0], new byte[0]);
        TestRunReport tooMuchOutput = new TestRunReport(137, 80, false, true, false, new byte[0], new byte[0]);
        TestRunReport oomKilled = new TestRunReport(137, 300, true, false, true, new byte[0], new byte[0]);

        assertThat(judge(timedOut).verdict()).isEqualTo(Verdict.TLE);
        assertThat(judge(tooMuchOutput)).isEqualTo(new Outcome(Verdict.WA, "출력이 너무 많아요."));
        // 커널이 메모리 부족으로 죽였다면 그사이 시간 제한을 넘었더라도 MLE다.
        assertThat(judge(oomKilled).verdict()).isEqualTo(Verdict.MLE);
    }

    @Test
    void runLongerThanTheTimeLimitIsTimeLimitExceededEvenIfTheRunnerDidNotFlagIt() {
        // 출력은 맞고 종료 코드도 0이지만, 잰 시간이 제한보다 1ms 길다. AC와 함께 제한을 넘은 시간이 나오면 안 된다.
        TestRunReport justOver = new TestRunReport(0, TIME_LIMIT_MS + 1, false, false, false,
                "3\n".getBytes(StandardCharsets.UTF_8), new byte[0]);
        TestRunReport exactlyAtTheLimit = new TestRunReport(0, TIME_LIMIT_MS, false, false, false,
                "3\n".getBytes(StandardCharsets.UTF_8), new byte[0]);

        assertThat(judge(justOver)).isEqualTo(new Outcome(Verdict.TLE, null));
        assertThat(judge(exactlyAtTheLimit)).isEqualTo(Outcome.PASSED);
    }

    @Test
    void uncaughtExceptionIsRuntimeErrorShowingTheExceptionLine() {
        Outcome outcome = judge(report(1, "", """
                Exception in thread "main" java.lang.ArrayIndexOutOfBoundsException: Index 5 out of bounds for length 5
                \tat Main.main(Main.java:7)
                """));

        assertThat(outcome).isEqualTo(new Outcome(Verdict.RE,
                "java.lang.ArrayIndexOutOfBoundsException: Index 5 out of bounds for length 5"));
    }

    @Test
    void heapExhaustionIsMemoryLimitExceeded() {
        Outcome exitedOnOom = judge(report(3, "", "Terminating due to java.lang.OutOfMemoryError: Java heap space\n"));
        Outcome uncaughtOom = judge(
                report(1, "", "Exception in thread \"main\" java.lang.OutOfMemoryError: GC overhead limit exceeded\n"));

        assertThat(exitedOnOom).isEqualTo(new Outcome(Verdict.MLE, "java.lang.OutOfMemoryError: Java heap space"));
        assertThat(uncaughtOom.verdict()).isEqualTo(Verdict.MLE);
    }

    @Test
    void theLastFailureLineIsWhatEndedTheProgram() {
        // 일꾼 스레드가 먼저 예외로 죽고, 그 뒤에 main이 힙을 다 써서 JVM이 끝났다. 판정은 마지막 줄을 따라 MLE다.
        Outcome outcome = judge(report(3, "", """
                Exception in thread "worker" java.lang.IllegalStateException: 일꾼 스레드가 실패했다
                \tat Main.lambda$main$0(Main.java:5)
                \tat java.base/java.lang.Thread.run(Thread.java:1583)
                Terminating due to java.lang.OutOfMemoryError: Java heap space
                """));

        assertThat(outcome).isEqualTo(new Outcome(Verdict.MLE, "java.lang.OutOfMemoryError: Java heap space"));
    }

    @Test
    void runningOutOfThreadsIsRuntimeErrorNotMemoryLimit() {
        Outcome outcome = judge(report(1, "", """
                [0.123s][warning][os,thread] Failed to start thread "Unknown thread" - pthread_create failed (EAGAIN)
                Exception in thread "main" java.lang.OutOfMemoryError: unable to create native thread: possibly out of memory or process/resource limits reached
                """));

        assertThat(outcome.verdict()).isEqualTo(Verdict.RE);
        assertThat(outcome.message()).startsWith("java.lang.OutOfMemoryError: unable to create native thread");
    }

    @Test
    void nonZeroExitWithoutExceptionShowsTheExitCode() {
        Outcome outcome = judge(report(1, "3\n", "디버그 출력\n"));

        assertThat(outcome).isEqualTo(new Outcome(Verdict.RE, "종료 코드가 0이 아니에요: 1"));
    }

    @Test
    void launcherErrorsAreShownAsTheyAre() {
        Outcome outcome = judge(report(1, "", """
                Error: Main method not found in class Main, please define the main method as:
                   public static void main(String[] args)
                """));

        assertThat(outcome).isEqualTo(new Outcome(Verdict.RE,
                "Error: Main method not found in class Main, please define the main method as:"));
    }

    @Test
    void longExceptionMessagesAreCutAtOneKilobyte() {
        String hugeMessage = "가".repeat(1000); // 3000바이트
        Outcome outcome = judge(
                report(1, "", "Exception in thread \"main\" java.lang.IllegalStateException: " + hugeMessage));

        assertThat(outcome.message().getBytes(StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(1024);
        assertThat(outcome.message()).startsWith("java.lang.IllegalStateException: 가가").endsWith("…");
    }

    private static Outcome judge(TestRunReport report) {
        return TestCaseJudge.judge(report, EXPECTED, TIME_LIMIT_MS);
    }

    private static TestRunReport report(int exitCode, String stdout, String stderr) {
        return new TestRunReport(exitCode, 50, false, false, false,
                stdout.getBytes(StandardCharsets.UTF_8), stderr.getBytes(StandardCharsets.UTF_8));
    }
}
