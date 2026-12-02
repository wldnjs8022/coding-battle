package com.codingbattle.api.problem;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.problem.ProblemSyncService.SyncResult;
import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.ProblemFormatException;
import com.codingbattle.common.problem.ProblemLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.FileSystemUtils;

/**
 * 테스트용 문제 폴더를 임시 폴더에 복사해서 고친 뒤 sync를 직접 불러 본다.
 * 다른 테스트도 같은 DB를 쓰므로, 끝날 때마다 원래 테스트용 문제 상태로 되돌린다.
 */
@IntegrationTest
class ProblemSyncServiceTest {

    private static final Path FIXTURE = Path.of(IntegrationTest.PROBLEMS_FIXTURE_DIR);
    private static final String NEW_SLUG = "aaa-first";

    @Autowired
    ProblemSyncService problemSyncService;

    @Autowired
    ProblemRepository problemRepository;

    @TempDir
    Path tempDir;

    @AfterEach
    void restoreFixtureProblems() {
        problemRepository.findBySlug(NEW_SLUG).ifPresent(problemRepository::delete);
        problemSyncService.sync(FIXTURE);
    }

    @Test
    void syncingTheSameFolderAgainChangesNothing() {
        Problem before = find("sum-two");

        SyncResult result = problemSyncService.sync(FIXTURE);

        assertThat(result).isEqualTo(new SyncResult(0, 0, 2, List.of()));
        assertThat(find("sum-two").getUpdatedAt()).isEqualTo(before.getUpdatedAt());
    }

    @Test
    void changedTestOutputUpdatesOnlyThatProblem() throws IOException {
        Path problems = copyFixture();
        Files.writeString(problems.resolve("sum-two/tests/04.out"), "0\n");
        Problem sumBefore = find("sum-two");
        Problem maxBefore = find("max-number");

        SyncResult result = problemSyncService.sync(problems);

        assertThat(result).isEqualTo(new SyncResult(0, 1, 1, List.of()));
        Problem sumAfter = find("sum-two");
        assertThat(sumAfter.getTestsetHash()).isNotEqualTo(sumBefore.getTestsetHash());
        assertThat(sumAfter.getUpdatedAt()).isAfter(sumBefore.getUpdatedAt());
        assertThat(sumAfter.getCreatedAt()).isEqualTo(sumBefore.getCreatedAt());

        Problem maxAfter = find("max-number");
        assertThat(maxAfter.getTestsetHash()).isEqualTo(maxBefore.getTestsetHash());
        assertThat(maxAfter.getUpdatedAt()).isEqualTo(maxBefore.getUpdatedAt());
    }

    /** 테스트 데이터뿐 아니라 problem.md의 어느 부분이 바뀌어도 그 문제를 고친다. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "title: 두 정수의 합      | title: 두 정수의 합 구하기",
            "timeLimitMs: 1000       | timeLimitMs: 1500",
            "memoryMb: 128           | memoryMb: 256",
            "A + B를 출력한다.        | A와 B의 합을 출력한다."})
    void changedProblemMdUpdatesTheProblem(String before, String after) throws IOException {
        Path problems = copyFixture();
        Path problemMd = problems.resolve("sum-two/problem.md");
        String original = Files.readString(problemMd);
        String changed = original.replace(before, after);
        assertThat(changed).isNotEqualTo(original); // 바꾸려던 줄이 정말 있었는지
        Files.writeString(problemMd, changed);
        Problem sumBefore = find("sum-two");

        SyncResult result = problemSyncService.sync(problems);

        assertThat(result).isEqualTo(new SyncResult(0, 1, 1, List.of()));
        ProblemDefinition expected = new ProblemLoader().load(problems.resolve("sum-two"));
        Problem sumAfter = find("sum-two");
        assertThat(sumAfter.getTitle()).isEqualTo(expected.title());
        assertThat(sumAfter.getStatementMd()).isEqualTo(expected.statementMd());
        assertThat(sumAfter.getTimeLimitMs()).isEqualTo(expected.timeLimitMs());
        assertThat(sumAfter.getMemoryMb()).isEqualTo(expected.memoryMb());
        assertThat(sumAfter.getUpdatedAt()).isAfter(sumBefore.getUpdatedAt());
    }

    /** 힌트도 문제 폴더에서 맞춘다. 대결은 앞의 두 단계만 쓴다. */
    @Test
    void changedOrRemovedHintsUpdateTheProblem() throws IOException {
        Path problems = copyFixture();
        Path hintsMd = problems.resolve("sum-two/hints.md");
        String original = Files.readString(hintsMd);
        String changed = original.replace("int에 다 들어갈까?", "int로 충분할까?");
        assertThat(changed).isNotEqualTo(original); // 바꾸려던 문장이 정말 있었는지
        Files.writeString(hintsMd, changed);

        assertThat(problemSyncService.sync(problems)).isEqualTo(new SyncResult(0, 1, 1, List.of()));
        assertThat(find("sum-two").getHints())
                .hasSize(2)
                .isEqualTo(new ProblemLoader().load(problems.resolve("sum-two")).hints())
                .first().asString().contains("int로 충분할까?");

        // hints.md를 지우면 힌트가 없는 문제가 된다.
        Files.delete(hintsMd);
        assertThat(problemSyncService.sync(problems)).isEqualTo(new SyncResult(0, 1, 1, List.of()));
        assertThat(find("sum-two").getHints()).isEmpty();
    }

    @Test
    void newFolderIsInsertedAndRemovedFolderIsKeptInDatabase() throws IOException {
        Path problems = copyFixture();
        FileSystemUtils.copyRecursively(problems.resolve("sum-two"), problems.resolve(NEW_SLUG));
        FileSystemUtils.deleteRecursively(problems.resolve("max-number"));

        SyncResult result = problemSyncService.sync(problems);

        assertThat(result).isEqualTo(new SyncResult(1, 0, 1, List.of("max-number")));
        assertThat(problemRepository.findBySlug("max-number")).isPresent();
        // 새 문제는 id가 가장 크지만 목록은 slug 순서라서 맨 앞에 온다.
        assertThat(problemRepository.findAllByOrderBySlugAsc())
                .extracting(Problem::getSlug)
                .containsExactly(NEW_SLUG, "max-number", "sum-two");
    }

    @Test
    void brokenProblemFolderStopsSyncWithoutTouchingTheDatabase() throws IOException {
        // 폴더는 이름순(max-number, sum-two)으로 읽는다. 앞의 max-number는 올바르게 바꾸고 뒤의 sum-two를 망가뜨린다.
        // 문제를 하나씩 읽으며 바로 저장하는 구현이었다면 sum-two에서 실패하기 전에 max-number를 이미 바꿨을 것이다.
        Path problems = copyFixture();
        Files.writeString(problems.resolve("max-number/tests/04.out"), "0\n");
        Files.writeString(problems.resolve("sum-two/problem.md"), "앞머리(---)가 없는 문제\n");
        Problem maxBefore = find("max-number");

        assertThatThrownBy(() -> problemSyncService.sync(problems))
                .isInstanceOf(ProblemFormatException.class)
                .hasMessageContaining("[sum-two]");

        // 모든 폴더를 검사한 다음에 DB를 건드리므로, 먼저 읽은 max-number도 바뀌지 않는다.
        Problem maxAfter = find("max-number");
        assertThat(maxAfter.getTestsetHash()).isEqualTo(maxBefore.getTestsetHash());
        assertThat(maxAfter.getUpdatedAt()).isEqualTo(maxBefore.getUpdatedAt());
    }

    private Problem find(String slug) {
        return problemRepository.findBySlug(slug).orElseThrow();
    }

    private Path copyFixture() throws IOException {
        Path copy = tempDir.resolve("problems");
        FileSystemUtils.copyRecursively(FIXTURE, copy);
        return copy;
    }
}
