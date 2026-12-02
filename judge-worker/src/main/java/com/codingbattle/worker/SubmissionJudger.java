package com.codingbattle.worker;

import com.codingbattle.common.judge.JudgeRequestMessage;
import com.codingbattle.common.judge.Verdict;
import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.ProblemFormatException;
import com.codingbattle.common.problem.ProblemLoader;
import com.codingbattle.judge.Judge;
import com.codingbattle.judge.JudgeRequest;
import com.codingbattle.judge.JudgeResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 채점 요청 하나를 judge-core의 채점기로 채점한다. 메시지를 주고받는 일(결과 보내기, ack)은 {@link JudgeRequestListener}가
 * 한다.
 *
 * <p>워커는 DB에 접근하지 않는다. 테스트케이스는 api와 같은 problems/ 폴더에서 채점할 때마다 새로 읽고, 채점 전과 후에
 * 요청에 든 테스트셋 해시와 비교해 api가 알고 있는 테스트와 같은지 확인한다.
 */
@Component
public class SubmissionJudger {

    private static final Logger log = LoggerFactory.getLogger(SubmissionJudger.class);

    static final String TESTSET_CHANGED_MESSAGE = "채점 워커가 가진 테스트케이스가 api가 알고 있는 것과 달라요. "
            + "그사이 문제의 테스트케이스가 바뀌었으니 api 서버를 다시 시작해 문제를 다시 읽게 한 뒤 다시 제출해 주세요.";

    private final Path problemsDir;
    private final Judge judge;
    private final ProblemLoader problemLoader = new ProblemLoader();

    /** 문제 폴더를 못 찾으면 여기서 예외가 나 워커가 뜨지 않는다. 그대로 뜨면 받는 요청을 모두 SYSTEM_ERROR로 끝내 버린다. */
    @Autowired
    public SubmissionJudger(ProblemsProperties problemsProperties, Judge judge) {
        this(problemsProperties.resolveDir(), judge);
    }

    SubmissionJudger(Path problemsDir, Judge judge) {
        this.problemsDir = problemsDir.toAbsolutePath().normalize();
        this.judge = judge;
        log.info("Reading problems from {}", this.problemsDir);
    }

    /**
     * 요청을 채점한다. 문제를 찾거나 읽지 못하면, 테스트셋 해시가 다르면 채점기를 부르지 않고 SYSTEM_ERROR 결과를 돌려준다.
     * 채점이 바깥에서 끊기면 {@link JudgeResult#interrupted()}가 켜진 결과가 그대로 돌아온다.
     *
     * <p>채점기는 채점하는 동안 테스트 파일을 다시 읽는다(입력은 runner에 보낼 때, 기대 출력은 테스트마다). 그래서 끝까지 채점한
     * 뒤에 문제를 다시 읽어 해시를 한 번 더 비교한다. 그사이 파일이 바뀌었거나 다시 읽지 못하면, 판정은 해시와 다른 테스트로 낸
     * 것일 수 있으므로 버리고 위와 같은 SYSTEM_ERROR를 돌려준다. 끊긴 채점은 어차피 다시 채점하므로 비교하지 않는다.
     */
    public JudgeResult judge(JudgeRequestMessage request) {
        long submissionId = request.submissionId();
        Optional<Path> problemDir = problemDir(request.problemSlug());
        if (problemDir.isEmpty()) {
            log.warn("Submission {}: problem '{}' is not in {}", submissionId, request.problemSlug(), problemsDir);
            return systemError("채점 워커에서 문제를 찾을 수 없어요: " + request.problemSlug()
                    + ". 워커가 읽는 problems/ 폴더(app.problems.dir)에 이 문제가 있는지 확인해 주세요.");
        }
        ProblemDefinition problem;
        try {
            problem = problemLoader.load(problemDir.get());
        } catch (ProblemFormatException e) {
            log.error("Submission {}: cannot read problem '{}'", submissionId, request.problemSlug(), e);
            return systemError("채점 워커가 문제 파일을 읽지 못했어요: " + e.getMessage());
        }
        if (!problem.testsetHash().equals(request.testsetHash())) {
            log.warn("Submission {}: test cases of '{}' changed (hash here {}, in the request {}); not judging",
                    submissionId, problem.slug(), problem.testsetHash(), request.testsetHash());
            return systemError(TESTSET_CHANGED_MESSAGE);
        }
        log.info("Submission {}: judging {} ({} test cases)", submissionId, problem.slug(), problem.testCases().size());
        JudgeResult result = judge.judge(new JudgeRequest(problem, request.code()));
        if (!result.interrupted() && !testsetUnchanged(problemDir.get(), request, result)) {
            return systemError(TESTSET_CHANGED_MESSAGE);
        }
        return result;
    }

    /** 채점이 끝난 뒤 문제를 다시 읽어, 테스트셋 해시가 아직 요청의 해시와 같으면 true. */
    private boolean testsetUnchanged(Path problemDir, JudgeRequestMessage request, JudgeResult result) {
        String hashNow;
        try {
            hashNow = problemLoader.load(problemDir).testsetHash();
        } catch (ProblemFormatException e) {
            log.warn("Submission {}: cannot read problem '{}' again after judging ({}); discarding the {} verdict",
                    request.submissionId(), request.problemSlug(), e.getMessage(), result.verdict());
            return false;
        }
        if (!hashNow.equals(request.testsetHash())) {
            log.warn("Submission {}: test cases of '{}' changed while judging (hash now {}, in the request {}); "
                    + "discarding the {} verdict",
                    request.submissionId(), request.problemSlug(), hashNow, request.testsetHash(), result.verdict());
            return false;
        }
        return true;
    }

    /**
     * problems/ 바로 아래의 폴더만 돌려준다. 요청은 메시지로 오고, 관리 화면에서 손으로 보낼 수도 있다. slug가
     * "../somewhere"이면 problems/ 밖의 폴더를 읽게 되므로, 정규화한 경로의 부모가 problems/인지 확인한다.
     */
    private Optional<Path> problemDir(String slug) {
        Path dir;
        try {
            dir = problemsDir.resolve(slug).normalize();
        } catch (InvalidPathException e) {
            return Optional.empty();
        }
        if (!problemsDir.equals(dir.getParent()) || !Files.isDirectory(dir)) {
            return Optional.empty();
        }
        return Optional.of(dir);
    }

    private static JudgeResult systemError(String message) {
        return new JudgeResult(Verdict.SYSTEM_ERROR, null, null, message);
    }
}
