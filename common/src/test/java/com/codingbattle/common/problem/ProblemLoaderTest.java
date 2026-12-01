package com.codingbattle.common.problem;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProblemLoaderTest {

    @TempDir
    Path root;

    private final ProblemLoader loader = new ProblemLoader();

    @Test
    void loadsStatementHintsAndTestsInNumericOrder() throws IOException {
        Path dir = problem("sum-two", """
                ---
                title: "두 수 더하기"
                timeLimitMs: 1500
                memoryMb: 128
                ---

                ## 문제

                두 수를 더한다.
                """);
        write(dir.resolve("hints.md"), """
                # 힌트
                ## 1단계
                입력을 두 개 읽는다.

                ## 2단계
                더해서 출력한다.
                """);
        test(dir, "02", "2 2\n", "4\n");
        test(dir, "10", "5 5\n", "10\n");
        test(dir, "01", "1 2\n", "3\n");

        ProblemDefinition problem = loader.load(dir);

        assertThat(problem.slug()).isEqualTo("sum-two");
        assertThat(problem.title()).isEqualTo("두 수 더하기");
        assertThat(problem.timeLimitMs()).isEqualTo(1500);
        assertThat(problem.memoryMb()).isEqualTo(128);
        assertThat(problem.statementMd()).isEqualTo("## 문제\n\n두 수를 더한다.");
        assertThat(problem.hints()).containsExactly("입력을 두 개 읽는다.", "더해서 출력한다.");
        assertThat(problem.testCases()).extracting(TestCase::name).containsExactly("01", "02", "10");
        assertThat(problem.testsetHash()).hasSize(64);
    }

    @Test
    void appliesDefaultLimitsAndAllowsMissingHints() throws IOException {
        Path dir = problem("defaults", """
                ---
                title: 기본값
                ---
                본문
                """);
        test(dir, "01", "1\n", "1\n");

        ProblemDefinition problem = loader.load(dir);

        assertThat(problem.timeLimitMs()).isEqualTo(ProblemLoader.DEFAULT_TIME_LIMIT_MS);
        assertThat(problem.memoryMb()).isEqualTo(ProblemLoader.DEFAULT_MEMORY_MB);
        assertThat(problem.hints()).isEmpty();
    }

    @Test
    void hashChangesWhenAnExpectedOutputChanges() throws IOException {
        Path dir = problem("hash", """
                ---
                title: 해시
                ---
                본문
                """);
        test(dir, "01", "1 2\n", "3\n");
        String before = loader.load(dir).testsetHash();

        write(dir.resolve("tests/01.out"), "4\n");
        String after = loader.load(dir).testsetHash();

        assertThat(after).isNotEqualTo(before);
        assertThat(loader.load(dir).testsetHash()).isEqualTo(after);
    }

    @Test
    void loadAllSortsByFolderNameAndSkipsTemplateFolders() throws IOException {
        for (String slug : List.of("bravo", "alpha")) {
            Path dir = problem(slug, "---\ntitle: " + slug + "\n---\n본문\n");
            test(dir, "01", "1\n", "1\n");
        }
        Files.createDirectories(root.resolve("_template"));
        Files.createDirectories(root.resolve(".hidden"));

        List<ProblemDefinition> problems = loader.loadAll(root);

        assertThat(problems).extracting(ProblemDefinition::slug).containsExactly("alpha", "bravo");
    }

    @Test
    void rejectsUnknownFrontMatterKey() throws IOException {
        Path dir = problem("typo", """
                ---
                title: 오타
                timelimitMs: 1000
                ---
                본문
                """);
        test(dir, "01", "1\n", "1\n");

        assertThatThrownBy(() -> loader.load(dir))
                .isInstanceOf(ProblemFormatException.class)
                .hasMessageContaining("[typo]")
                .hasMessageContaining("timelimitMs");
    }

    @Test
    void rejectsMissingTitle() throws IOException {
        Path dir = problem("no-title", "---\nmemoryMb: 64\n---\n본문\n");
        test(dir, "01", "1\n", "1\n");

        assertThatThrownBy(() -> loader.load(dir)).hasMessageContaining("title");
    }

    @Test
    void rejectsOutOfRangeLimit() throws IOException {
        Path dir = problem("too-slow", "---\ntitle: 느림\ntimeLimitMs: 60000\n---\n본문\n");
        test(dir, "01", "1\n", "1\n");

        assertThatThrownBy(() -> loader.load(dir)).hasMessageContaining("timeLimitMs");
    }

    @Test
    void rejectsInputWithoutOutput() throws IOException {
        Path dir = problem("half", "---\ntitle: 반쪽\n---\n본문\n");
        test(dir, "01", "1\n", "1\n");
        write(dir.resolve("tests/02.in"), "2\n");

        assertThatThrownBy(() -> loader.load(dir)).hasMessageContaining("02.in has no matching .out");
    }

    @Test
    void rejectsUnexpectedFileInTests() throws IOException {
        Path dir = problem("stray", "---\ntitle: 잡동사니\n---\n본문\n");
        test(dir, "01", "1\n", "1\n");
        write(dir.resolve("tests/notes.txt"), "memo");

        assertThatThrownBy(() -> loader.load(dir)).hasMessageContaining("notes.txt");
    }

    @Test
    void rejectsBadFolderName() throws IOException {
        Path dir = problem("Bad_Name", "---\ntitle: 이름\n---\n본문\n");
        test(dir, "01", "1\n", "1\n");

        assertThatThrownBy(() -> loader.load(dir)).hasMessageContaining("folder name");
    }

    @Test
    void rejectsFolderNameLongerThanTheDatabaseColumn() throws IOException {
        Path dir = problem("a".repeat(65), "---\ntitle: 긴 이름\n---\n본문\n");
        test(dir, "01", "1\n", "1\n");

        assertThatThrownBy(() -> loader.load(dir)).hasMessageContaining("longer than 64 characters");
    }

    @Test
    void rejectsMissingFrontMatter() throws IOException {
        Path dir = problem("plain", "# 제목만 있음\n");
        test(dir, "01", "1\n", "1\n");

        assertThatThrownBy(() -> loader.load(dir)).hasMessageContaining("front matter");
    }

    private Path problem(String slug, String problemMd) throws IOException {
        Path dir = root.resolve(slug);
        Files.createDirectories(dir.resolve("tests"));
        write(dir.resolve("problem.md"), problemMd);
        return dir;
    }

    private static void test(Path dir, String name, String input, String output) throws IOException {
        write(dir.resolve("tests/" + name + ".in"), input);
        write(dir.resolve("tests/" + name + ".out"), output);
    }

    private static void write(Path file, String content) throws IOException {
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
