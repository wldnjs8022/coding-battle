package com.codingbattle.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.common.judge.JudgeRequestMessage;
import com.codingbattle.common.judge.Verdict;
import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.ProblemLoader;
import com.codingbattle.judge.Judge;
import com.codingbattle.judge.JudgeRequest;
import com.codingbattle.judge.JudgeResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 요청에서 문제 폴더를 찾고 채점기에 넘기는 부분과 테스트셋 해시 확인. RabbitMQ와 Spring 없이 임시 폴더로 확인한다. */
class SubmissionJudgerTest {

    private static final String CODE = "public class Main { }";

    @TempDir
    Path root;

    private final List<JudgeRequest> judged = new ArrayList<>();

    @Test
    void passesTheProblemAndCodeToTheJudgeAndReturnsItsResultAsIs() throws IOException {
        Path problemsDir = Files.createDirectories(root.resolve("problems"));
        ProblemDefinition problem = writeProblem(problemsDir.resolve("sum-two"));
        // 끊긴 채점의 표시(interrupted)도 그대로 돌려줘야 listener가 결과를 보내지 않고 요청을 돌려놓는다.
        SubmissionJudger judger = new SubmissionJudger(problemsDir, judgeReturning(FakeJudge.INTERRUPTED));

        JudgeResult result = judger.judge(new JudgeRequestMessage(1, "sum-two", problem.testsetHash(), CODE));

        assertThat(result).isEqualTo(FakeJudge.INTERRUPTED);
        assertThat(judged).singleElement().satisfies(request -> {
            assertThat(request.problem()).isEqualTo(problem);
            assertThat(request.sourceCode()).isEqualTo(CODE);
        });
    }

    @Test
    void doesNotReadAProblemOutsideTheProblemsFolder() throws IOException {
        Path problemsDir = Files.createDirectories(root.resolve("problems"));
        // problems/ 밖에 있는 진짜 문제 폴더. 해시까지 맞게 보내도 읽지 않아야 한다.
        ProblemDefinition outside = writeProblem(root.resolve("outside").resolve("secret"));
        SubmissionJudger judger = new SubmissionJudger(problemsDir, judgeReturning(FakeJudge.ACCEPTED));

        JudgeResult result = judger.judge(
                new JudgeRequestMessage(2, "../outside/secret", outside.testsetHash(), CODE));

        assertThat(result.verdict()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.message()).contains("문제를 찾을 수 없어요");
        assertThat(judged).isEmpty();
    }

    @Test
    void unreadableProblemIsSystemErrorWithoutJudging() throws IOException {
        Path problemsDir = Files.createDirectories(root.resolve("problems"));
        Path broken = Files.createDirectories(problemsDir.resolve("broken"));
        Files.writeString(broken.resolve("problem.md"), "앞머리(---)가 없는 problem.md\n");
        SubmissionJudger judger = new SubmissionJudger(problemsDir, judgeReturning(FakeJudge.ACCEPTED));

        JudgeResult result = judger.judge(new JudgeRequestMessage(3, "broken", "any-hash", CODE));

        assertThat(result.verdict()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.message()).contains("문제 파일을 읽지 못했어요", "[broken]");
        assertThat(result.interrupted()).isFalse();
        assertThat(judged).isEmpty();
    }

    @Test
    void testCasesEditedDuringJudgingMakeTheResultSystemError() throws IOException {
        // 채점하는 동안 누가 기대 출력을 고쳐 저장했다(예: gen/Gen.java 맨 위의 for 문으로 정답 풀이를 돌려 .out을 다시
        // 만들었다). 채점기는 기대 출력을 테스트마다 다시
        // 읽으므로, 이 판정은 요청의 해시와 다른 테스트로 낸 것일 수 있다. 그대로 보내면 맞는 코드에 WA가 영영 남을 수 있다.
        Path problemsDir = Files.createDirectories(root.resolve("problems"));
        Path sumTwo = copyFixture("sum-two", problemsDir);
        String hashBeforeJudging = new ProblemLoader().load(sumTwo).testsetHash();
        SubmissionJudger judger = new SubmissionJudger(problemsDir, judgeThatChangesTheTestsAndReturns(
                () -> Files.writeString(sumTwo.resolve("tests").resolve("02.out"), "0\n"),
                new JudgeResult(Verdict.WA, "02", 15, null)));

        JudgeResult result = judger.judge(new JudgeRequestMessage(4, "sum-two", hashBeforeJudging, CODE));

        assertThat(judged).hasSize(1);
        assertThat(result.verdict()).as(result.toString()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.message()).isEqualTo(SubmissionJudger.TESTSET_CHANGED_MESSAGE);
        assertThat(result.interrupted()).isFalse();
    }

    @Test
    void testCasesThatCannotBeReadAfterJudgingMakeTheResultSystemError() throws IOException {
        // 채점하는 동안 기대 출력 파일 하나가 지워졌다(다시 만드는 중이다). 끝난 뒤 문제를 다시 읽지 못하니 테스트가 그대로인지
        // 알 수 없다. 이때도 판정을 믿지 않는다.
        Path problemsDir = Files.createDirectories(root.resolve("problems"));
        Path sumTwo = copyFixture("sum-two", problemsDir);
        String hashBeforeJudging = new ProblemLoader().load(sumTwo).testsetHash();
        SubmissionJudger judger = new SubmissionJudger(problemsDir, judgeThatChangesTheTestsAndReturns(
                () -> Files.delete(sumTwo.resolve("tests").resolve("02.out")),
                FakeJudge.ACCEPTED));

        JudgeResult result = judger.judge(new JudgeRequestMessage(5, "sum-two", hashBeforeJudging, CODE));

        assertThat(judged).hasSize(1);
        assertThat(result.verdict()).as(result.toString()).isEqualTo(Verdict.SYSTEM_ERROR);
        assertThat(result.message()).isEqualTo(SubmissionJudger.TESTSET_CHANGED_MESSAGE);
    }

    /** 받은 요청을 적어 두고 result를 돌려주는 채점기. */
    private Judge judgeReturning(JudgeResult result) {
        return request -> {
            judged.add(request);
            return result;
        };
    }

    /** 채점하는 도중에 테스트 파일을 바꾸고(change) result를 돌려주는 채점기. */
    private Judge judgeThatChangesTheTestsAndReturns(FileChange change, JudgeResult result) {
        return request -> {
            judged.add(request);
            try {
                change.apply();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return result;
        };
    }

    private interface FileChange {
        void apply() throws IOException;
    }

    /** 통합 테스트가 쓰는 테스트용 문제 폴더를 problemsDir 아래로 복사한다. 원본은 다른 테스트도 읽으므로 고치지 않는다. */
    private static Path copyFixture(String slug, Path problemsDir) throws IOException {
        Path source = Path.of(WorkerIntegrationTest.PROBLEMS_FIXTURE_DIR, slug);
        Path target = problemsDir.resolve(slug);
        try (Stream<Path> files = Files.walk(source)) {
            for (Path file : files.toList()) {
                Files.copy(file, target.resolve(source.relativize(file).toString()));
            }
        }
        return target;
    }

    /** 테스트케이스 하나짜리 문제 폴더를 만들고 읽어 둔다. */
    private static ProblemDefinition writeProblem(Path dir) throws IOException {
        Files.createDirectories(dir.resolve("tests"));
        Files.writeString(dir.resolve("problem.md"), """
                ---
                title: 두 정수의 합
                ---

                A + B를 출력한다.
                """);
        Files.writeString(dir.resolve("tests").resolve("01.in"), "3 5\n");
        Files.writeString(dir.resolve("tests").resolve("01.out"), "8\n");
        return new ProblemLoader().load(dir);
    }
}
