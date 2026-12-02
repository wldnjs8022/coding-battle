package com.codingbattle.worker;

import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 문제 폴더 설정 (application.yml의 app.problems).
 *
 * <p>api의 {@code com.codingbattle.api.problem.ProblemsProperties}와 같은 규칙으로 찾는다. 워커와 api가 같은 problems/
 * 폴더를 읽어야 테스트셋 해시가 맞으므로 찾는 규칙도 같아야 한다. 한쪽을 고치면 다른 쪽도 고친다.
 *
 * @param dir problems/ 폴더 경로. 상대 경로면 실행한 작업 폴더를 기준으로 찾는다
 */
@ConfigurationProperties("app.problems")
public record ProblemsProperties(@DefaultValue("problems") String dir) {

    /** 지금 작업 폴더를 기준으로 실제 문제 폴더를 찾는다. */
    public Path resolveDir() {
        return resolveDir(Path.of("").toAbsolutePath());
    }

    /**
     * 상대 경로인데 workingDir 아래에 없으면 한 단계 위(../)에서도 찾는다. bootRun은 프로젝트 루트에서,
     * IntelliJ는 보통 judge-worker/ 폴더에서 실행하기 때문이다. 둘 다 없으면 찾아본 경로를 모두 적어서 실패한다.
     */
    Path resolveDir(Path workingDir) {
        // 환경 변수 APP_PROBLEMS_DIR를 빈 값으로 두면 dir이 ""가 되고, 그러면 작업 폴더 자체를 문제 폴더로 착각한다.
        if (dir.isBlank()) {
            throw new IllegalStateException("app.problems.dir is empty. Set it to the problems/ folder.");
        }
        Path configured = Path.of(dir);
        Path candidate = workingDir.resolve(configured).normalize();
        if (Files.isDirectory(candidate)) {
            return candidate;
        }
        if (configured.isAbsolute()) {
            throw new IllegalStateException("Problems folder not found: " + candidate
                    + ". Set app.problems.dir to the problems/ folder.");
        }
        Path parentCandidate = workingDir.resolve("..").resolve(configured).normalize();
        if (Files.isDirectory(parentCandidate)) {
            return parentCandidate;
        }
        throw new IllegalStateException("Problems folder not found. Tried " + candidate + " and " + parentCandidate
                + ". Set app.problems.dir to the problems/ folder.");
    }
}
