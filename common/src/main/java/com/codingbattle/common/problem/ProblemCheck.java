package com.codingbattle.common.problem;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * problems/ 폴더(또는 문제 폴더 하나)를 읽어 보고 요약을 출력한다. 형식이 틀리면 종료 코드 1.
 *
 * <pre>
 * ./gradlew :common:checkProblems
 * </pre>
 */
public final class ProblemCheck {

    private ProblemCheck() {
    }

    public static void main(String[] args) {
        Path target = Path.of(args.length > 0 ? args[0] : "problems");
        ProblemLoader loader = new ProblemLoader();
        try {
            List<ProblemDefinition> problems = Files.isRegularFile(target.resolve("problem.md"))
                    ? List.of(loader.load(target))
                    : loader.loadAll(target);
            for (ProblemDefinition problem : problems) {
                System.out.printf("%-24s tests=%-3d hints=%d limit=%dms/%dMB hash=%s  %s%n",
                        problem.slug(),
                        problem.testCases().size(),
                        problem.hints().size(),
                        problem.timeLimitMs(),
                        problem.memoryMb(),
                        problem.testsetHash().substring(0, 12),
                        problem.title());
            }
            System.out.println(problems.size() + " problem(s) OK");
        } catch (ProblemFormatException e) {
            System.err.println("ERROR " + e.getMessage());
            System.exit(1);
        }
    }
}
