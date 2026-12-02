package com.codingbattle.judge;

import com.codingbattle.common.judge.Verdict;
import com.codingbattle.judge.RunnerProtocol.TestRunReport;
import java.nio.charset.StandardCharsets;

/**
 * runner가 보낸 테스트 하나의 실행 결과와 기대 출력으로 그 테스트의 판정을 낸다.
 *
 * <p>위에서부터 처음 맞는 줄이 판정이 된다.
 * <ol>
 *   <li>메모리가 모자라 커널(OOM killer)이 프로세스를 죽였다 → MLE</li>
 *   <li>시간 제한을 넘겨 runner가 끝냈거나, 잰 시간이 제한보다 길다 → TLE</li>
 *   <li>출력이 상한을 넘어 runner가 끝냈다 → WA("출력이 너무 많아요.")</li>
 *   <li>종료 코드가 0이 아니다 → 힙이 모자랐으면(OutOfMemoryError) MLE, 그 밖의 예외나 System.exit(n)이면 RE</li>
 *   <li>출력을 비교해 같으면 통과, 다르면 WA</li>
 * </ol>
 */
final class TestCaseJudge {

    /** 테스트 하나의 판정. 통과하면 verdict가 AC다. */
    record Outcome(Verdict verdict, String message) {

        static final Outcome PASSED = new Outcome(Verdict.AC, null);

        boolean passed() {
            return verdict == Verdict.AC;
        }
    }

    private TestCaseJudge() {
    }

    static Outcome judge(TestRunReport report, byte[] expectedOutput, int timeLimitMs) {
        if (report.oomKilled()) {
            return new Outcome(Verdict.MLE, JudgeMessages.KILLED_FOR_MEMORY);
        }
        // runner의 "시간 초과" 표시만 믿지 않고 잰 시간도 본다. 제한 시간 바로 뒤에 끝나 표시가 빠졌더라도
        // AC인데 걸린 시간이 제한보다 긴 결과는 나오지 않는다.
        if (report.timedOut() || report.timeMs() > timeLimitMs) {
            return new Outcome(Verdict.TLE, null);
        }
        if (report.outputLimitExceeded()) {
            return new Outcome(Verdict.WA, JudgeMessages.OUTPUT_LIMIT_EXCEEDED);
        }
        if (report.exitCode() != 0) {
            return runtimeFailure(report.exitCode(), new String(report.stderr(), StandardCharsets.UTF_8));
        }
        return OutputComparator.matches(report.stdout(), expectedOutput)
                ? Outcome.PASSED
                : new Outcome(Verdict.WA, null);
    }

    static Outcome runtimeFailure(int exitCode, String stderr) {
        String failureLine = findFailureLine(stderr);
        if (failureLine == null) {
            return new Outcome(Verdict.RE, JudgeMessages.nonZeroExit(exitCode));
        }
        String message = JudgeMessages.truncate(failureLine, JudgeMessages.MAX_EXCEPTION_BYTES);
        return new Outcome(isMemoryError(failureLine) ? Verdict.MLE : Verdict.RE, message);
    }

    /**
     * stderr에서 프로그램이 왜 끝났는지 알려 주는 줄을 찾는다. 그런 줄이 여럿이면 마지막 것이다. 프로그램을 끝낸
     * 이유는 맨 나중에 찍히고, 앞의 것은 먼저 죽은 다른 스레드의 예외일 수 있다. 없으면 null.
     * <pre>
     * Exception in thread "main" java.lang.ArithmeticException: / by zero   잡히지 않은 예외
     * Terminating due to java.lang.OutOfMemoryError: Java heap space        -XX:+ExitOnOutOfMemoryError
     * Error: Main method not found in class Main, ...                       java 실행기 자체의 오류
     * </pre>
     * 예외 줄은 'Exception in thread "main" ' 부분을 떼고 예외 이름부터 돌려준다.
     */
    static String findFailureLine(String stderr) {
        String lastFound = null;
        for (String line : stderr.lines().toList()) {
            String reason = failureReason(line);
            if (reason != null) {
                lastFound = reason;
            }
        }
        return lastFound;
    }

    /** 한 줄이 위 세 가지 중 하나면 보여 줄 부분을, 아니면 null을 돌려준다. */
    private static String failureReason(String line) {
        if (line.startsWith("Exception in thread \"")) {
            int nameEnd = line.indexOf("\" ", "Exception in thread \"".length());
            return nameEnd >= 0 ? line.substring(nameEnd + 2) : line;
        }
        if (line.startsWith("Terminating due to ")) {
            return line.substring("Terminating due to ".length());
        }
        if (line.startsWith("Error: ")) {
            return line;
        }
        return null;
    }

    /** "unable to create native thread"도 OutOfMemoryError지만, 메모리가 아니라 프로세스·스레드 수 제한에 걸린 것이라 RE다. */
    private static boolean isMemoryError(String failureLine) {
        return failureLine.startsWith("java.lang.OutOfMemoryError")
                && !failureLine.contains("unable to create native thread");
    }
}
