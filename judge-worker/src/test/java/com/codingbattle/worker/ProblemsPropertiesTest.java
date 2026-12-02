package com.codingbattle.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 문제 폴더를 어디서 찾는지. Spring 없이 작업 폴더만 바꿔 가며 확인한다. api의 ProblemsPropertiesTest와 같은 규칙이다. */
class ProblemsPropertiesTest {

    @TempDir
    Path repoRoot;

    @Test
    void findsRelativeFolderUnderWorkingDirectory() throws IOException {
        Path problems = Files.createDirectories(repoRoot.resolve("problems"));

        assertThat(new ProblemsProperties("problems").resolveDir(repoRoot)).isEqualTo(problems);
    }

    @Test
    void fallsBackToParentFolderWhenRunFromModuleFolder() throws IOException {
        Path problems = Files.createDirectories(repoRoot.resolve("problems"));
        Path workerDir = Files.createDirectories(repoRoot.resolve("judge-worker"));

        assertThat(new ProblemsProperties("problems").resolveDir(workerDir)).isEqualTo(problems);
    }

    @Test
    void usesAbsolutePathAsIs() throws IOException {
        Path problems = Files.createDirectories(repoRoot.resolve("somewhere/problems"));

        assertThat(new ProblemsProperties(problems.toString()).resolveDir(repoRoot.resolve("judge-worker")))
                .isEqualTo(problems);
    }

    @Test
    void rejectsEmptySettingInsteadOfUsingTheWorkingDirectory() throws IOException {
        // 빈 값을 그대로 쓰면 작업 폴더(프로젝트 루트) 자체가 문제 폴더가 되어 api/, common/을 문제로 읽으려 한다.
        Files.createDirectories(repoRoot.resolve("judge-worker"));

        assertThatThrownBy(() -> new ProblemsProperties("").resolveDir(repoRoot))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.problems.dir is empty");
    }

    @Test
    void failsNamingBothPathsWhenNeitherExists() throws IOException {
        Path workerDir = Files.createDirectories(repoRoot.resolve("judge-worker"));

        assertThatThrownBy(() -> new ProblemsProperties("problems").resolveDir(workerDir))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(workerDir.resolve("problems").toString())
                .hasMessageContaining(repoRoot.resolve("problems").toString());
    }
}
