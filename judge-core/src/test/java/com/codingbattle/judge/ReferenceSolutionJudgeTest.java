package com.codingbattle.judge;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.common.judge.Verdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * problems/의 풀이로 정상적인 판정(AC, TLE, WA, CE)을 확인한다. 진짜 Docker 컨테이너에서 채점한다.
 */
class ReferenceSolutionJudgeTest extends DockerJudgeTestSupport {

    @ParameterizedTest
    @ValueSource(strings = {"bracket-balance", "coin-change", "maze-escape", "pair-sum", "range-sum"})
    void referenceSolutionIsAcceptedWellWithinTheTimeLimit(String slug) {
        JudgeResult result = judge(slug, solution(slug, "Main.java"));

        System.out.printf("[reference] %s: %s maxTimeMs=%d%n", slug, result.verdict(), result.maxTimeMs());
        assertThat(result.verdict()).as(result.toString()).isEqualTo(Verdict.AC);
        assertThat(result.failedCase()).isNull();
        assertThat(result.message()).isNull();
        // 시간 제한은 2초지만, 정답 풀이는 JVM을 띄우는 시간까지 합쳐도 1초 안에 끝나야 한다.
        assertThat(result.maxTimeMs()).isPositive().isLessThan(1000);
    }

    @Test
    void bruteForceRangeSumExceedsTheTimeLimit() {
        // 질문마다 구간을 직접 더하는 O(N * Q) 풀이. 넓은 구간이 10만 개 나오는 테스트에서 2초를 넘는다.
        JudgeResult result = judge("range-sum", solution("range-sum", "Brute.java"));

        System.out.printf("[reference] range-sum Brute: %s failedCase=%s maxTimeMs=%d%n",
                result.verdict(), result.failedCase(), result.maxTimeMs());
        assertThat(result.verdict()).as(result.toString()).isEqualTo(Verdict.TLE);
        assertThat(result.failedCase()).isNotNull();
        assertThat(result.maxTimeMs()).isGreaterThanOrEqualTo(problem("range-sum").timeLimitMs());
    }

    @Test
    void countingPairsInIntIsWrongWhenTheAnswerOverflows() {
        String reference = solution("pair-sum", "Main.java");
        String countsInInt = reference.replace("long pairs = 0;", "int pairs = 0;");
        assertThat(countsInInt).isNotEqualTo(reference);

        JudgeResult result = judge("pair-sum", countsInInt);

        // tests/11의 답은 19,999,900,000으로 int(최대 약 21억)를 넘는다. 그 앞의 답은 모두 int에 들어간다.
        assertThat(result.verdict()).as(result.toString()).isEqualTo(Verdict.WA);
        assertThat(result.failedCase()).isEqualTo("11");
        assertThat(result.message()).isNull();
        assertThat(result.maxTimeMs()).isPositive();
    }

    @Test
    void syntaxErrorIsCompileErrorWithTheCompilerMessage() {
        JudgeResult result = judge("pair-sum", """
                public class Main {
                    public static void main(String[] args) {
                        System.out.println("세미콜론이 없다")
                    }
                }
                """);

        assertThat(result.verdict()).isEqualTo(Verdict.CE);
        // javac 출력의 경로는 컨테이너 안 경로(/tmp/judge/src/...) 대신 Main.java로 보인다.
        assertThat(result.message()).contains("Main.java:3").contains("';' expected").doesNotContain("/tmp");
        // javac는 틀린 줄을 그대로 보여 준다. 한글이 깨지지 않고 오는지도 본다.
        assertThat(result.message()).contains("세미콜론이 없다");
        assertThat(result.failedCase()).isNull();
        assertThat(result.maxTimeMs()).isNull();
    }

    @Test
    void uncaughtExceptionIsRuntimeErrorShowingTheExceptionLine() {
        JudgeResult result = judge("pair-sum", """
                public class Main {
                    public static void main(String[] args) {
                        throw new IllegalStateException("입력을 읽지 못했어요");
                    }
                }
                """);

        assertThat(result.verdict()).isEqualTo(Verdict.RE);
        assertThat(result.failedCase()).isEqualTo("01");
        assertThat(result.message()).isEqualTo("java.lang.IllegalStateException: 입력을 읽지 못했어요");
    }

    @Test
    void packageDeclarationIsCompileError() {
        JudgeResult result = judge("pair-sum", "package com.example;\n\n" + solution("pair-sum", "Main.java"));

        assertThat(result.verdict()).isEqualTo(Verdict.CE);
        assertThat(result.message()).isEqualTo(JudgeMessages.PACKAGE_DECLARED);
    }

    @Test
    void sourceWithoutMainClassIsCompileError() {
        JudgeResult result = judge("pair-sum", """
                class Solution {
                    public static void main(String[] args) {
                        System.out.println(3);
                    }
                }
                """);

        assertThat(result.verdict()).isEqualTo(Verdict.CE);
        assertThat(result.message()).isEqualTo(JudgeMessages.NO_MAIN_CLASS);
    }
}
