package com.codingbattle.judge;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.ProblemLoader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Timeout;

/**
 * 진짜 Docker로 채점하는 테스트의 공통 준비물.
 *
 * <ul>
 *   <li>문제는 진짜 problems/ 폴더(시스템 속성 problems.dir)에서 한 번만 읽어 모든 테스트가 같이 쓴다.</li>
 *   <li>이미지는 build.gradle의 buildJudgeImage가 테스트 전에 만든다(시스템 속성 judge.image).</li>
 *   <li>테스트가 끝날 때마다 docker ps -a로 judge- 컨테이너를 찾아, 이 테스트가 만든 것이 하나도 남지 않았는지 본다.
 *       다른 프로그램(예: 같은 컴퓨터에서 도는 api 테스트)이 만든 judge- 컨테이너와 헷갈리지 않게, 테스트용
 *       {@link RecordingDockerJudge}가 만든 이름만 따진다.</li>
 * </ul>
 */
@Timeout(value = 3, unit = TimeUnit.MINUTES)
abstract class DockerJudgeTestSupport {

    static final Path PROBLEMS_DIR = Path.of(System.getProperty("problems.dir", "../problems"));
    static final String IMAGE = System.getProperty("judge.image", DockerJudgeSettings.DEFAULT_IMAGE);
    static final Map<String, ProblemDefinition> PROBLEMS = new ProblemLoader().loadAll(PROBLEMS_DIR).stream()
            .collect(Collectors.toMap(ProblemDefinition::slug, Function.identity()));

    private static final Set<String> CREATED_CONTAINERS = ConcurrentHashMap.newKeySet();

    static final DockerJudge JUDGE = recordingJudge(new DockerJudgeSettings("docker", IMAGE));

    @AfterEach
    void leavesNoJudgeContainerBehind() {
        // doesNotContainAnyElementsOf는 비교할 목록이 비어 있으면 예외를 던진다. 컨테이너를 만들지 않는 테스트 하나만
        // 돌릴 때(IDE에서 하나만 실행할 때 등)도 통과하도록 noneMatch로 확인한다.
        assertThat(judgeContainers()).noneMatch(CREATED_CONTAINERS::contains);
    }

    static JudgeResult judge(String slug, String sourceCode) {
        return JUDGE.judge(new JudgeRequest(problem(slug), sourceCode));
    }

    static ProblemDefinition problem(String slug) {
        ProblemDefinition problem = PROBLEMS.get(slug);
        assertThat(problem).as("problem %s in %s", slug, PROBLEMS_DIR).isNotNull();
        return problem;
    }

    /** problems/{slug}/solution/{fileName}. Brute.java처럼 클래스 이름이 Main이 아니면 Main으로 바꿔서 돌려준다. */
    static String solution(String slug, String fileName) {
        try {
            String source = Files.readString(PROBLEMS_DIR.resolve(slug).resolve("solution").resolve(fileName));
            String className = fileName.substring(0, fileName.length() - ".java".length());
            return source.replace("class " + className + " ", "class Main ");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static DockerJudge recordingJudge(DockerJudgeSettings settings) {
        return new RecordingDockerJudge(settings, UnaryOperator.identity());
    }

    /** 제한 값을 바꿔서 채점하는 DockerJudge. 컴파일 제한이나 전체 제한 시간 같은 안전장치를 확인할 때 쓴다. */
    static DockerJudge recordingJudge(UnaryOperator<SandboxLimits> adjustLimits) {
        return new RecordingDockerJudge(new DockerJudgeSettings("docker", IMAGE), adjustLimits);
    }

    /** 시간 제한만 바꾼 문제. */
    static ProblemDefinition withTimeLimit(ProblemDefinition problem, int timeLimitMs) {
        return new ProblemDefinition(problem.slug(), problem.title(), problem.statementMd(), timeLimitMs,
                problem.memoryMb(), problem.hints(), problem.testCases(), problem.testsetHash());
    }

    /** 만든 컨테이너 이름을 기억하는 DockerJudge. 나머지 동작은 그대로다. */
    private static final class RecordingDockerJudge extends DockerJudge {

        private final UnaryOperator<SandboxLimits> adjustLimits;

        RecordingDockerJudge(DockerJudgeSettings settings, UnaryOperator<SandboxLimits> adjustLimits) {
            super(settings);
            this.adjustLimits = adjustLimits;
        }

        @Override
        String newContainerName() {
            String name = super.newContainerName();
            CREATED_CONTAINERS.add(name);
            return name;
        }

        @Override
        SandboxLimits limitsFor(ProblemDefinition problem) throws IOException {
            return adjustLimits.apply(super.limitsFor(problem));
        }
    }

    /** docker ps -a --filter name=judge- 의 컨테이너 이름들. */
    static List<String> judgeContainers() {
        try {
            Process ps = new ProcessBuilder("docker", "ps", "-a", "--filter", "name=judge-", "--format", "{{.Names}}")
                    .redirectErrorStream(true)
                    .start();
            String output = new String(ps.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(ps.waitFor(30, TimeUnit.SECONDS)).isTrue();
            assertThat(ps.exitValue()).as("docker ps: %s", output).isZero();
            return output.lines().filter(line -> !line.isBlank()).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
