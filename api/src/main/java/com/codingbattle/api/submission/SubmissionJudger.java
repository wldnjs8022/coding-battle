package com.codingbattle.api.submission;

import com.codingbattle.api.problem.ProblemsProperties;
import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.ProblemLoader;
import com.codingbattle.judge.Judge;
import com.codingbattle.judge.JudgeRequest;
import com.codingbattle.judge.JudgeResult;
import com.codingbattle.judge.Verdict;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 제출 하나를 채점한다. {@link JudgeQueue}의 채점 스레드에서 불린다.
 *
 * <p>트랜잭션으로 감싸지 않는다. 채점은 몇 초씩 걸리는데, 그동안 트랜잭션을 열어 두면 DB 커넥션을 계속 붙잡게 된다.
 * 대신 DB 작업(상태 바꾸기, 코드 읽기, 결과 쓰기)은 각각 짧은 쿼리 하나로 끝낸다.
 */
@Component
public class SubmissionJudger {

    private static final Logger log = LoggerFactory.getLogger(SubmissionJudger.class);

    static final String JUDGE_ERROR_MESSAGE = "채점 중에 서버에 문제가 생겼어요. 잠시 후 다시 제출해 주세요.";

    private final SubmissionRepository submissionRepository;
    private final SubmissionStatusUpdater statusUpdater;
    private final ProblemsProperties problemsProperties;
    private final Judge judge;
    private final ProblemLoader problemLoader = new ProblemLoader();

    public SubmissionJudger(
            SubmissionRepository submissionRepository,
            SubmissionStatusUpdater statusUpdater,
            ProblemsProperties problemsProperties,
            Judge judge) {
        this.submissionRepository = submissionRepository;
        this.statusUpdater = statusUpdater;
        this.problemsProperties = problemsProperties;
        this.judge = judge;
    }

    /** PENDING → JUDGING으로 바꾸고, 채점하고, 결과와 함께 DONE으로 바꾼다. */
    public void judge(long submissionId) {
        if (!statusUpdater.startJudging(submissionId)) {
            // 대기열에서 기다리는 사이에 다른 곳이 먼저 끝낸 제출이다.
            log.info("Submission {} is no longer pending; skipping it", submissionId);
            return;
        }
        JudgeResult result = runJudge(submissionId);
        if (statusUpdater.finishJudging(submissionId, result, Instant.now())) {
            log.info("Judged submission {}: {}", submissionId, result.verdict());
        } else {
            log.warn("Submission {} was finished elsewhere while judging; dropping the {} result",
                    submissionId, result.verdict());
        }
    }

    /** 채점기에서 무슨 예외가 나든 SYSTEM_ERROR 결과로 바꾼다. 예외 메시지는 사용자에게 보여 주지 않고 로그에만 남긴다. */
    private JudgeResult runJudge(long submissionId) {
        try {
            JudgeTarget target = submissionRepository.findJudgeTarget(submissionId)
                    .orElseThrow(() -> new IllegalStateException("Submission " + submissionId + " not found"));
            // 테스트케이스는 DB에 없고 문제 폴더에만 있다. 시작할 때 동기화한 그 폴더에서 읽는다.
            ProblemDefinition problem = problemLoader.load(problemsProperties.resolveDir().resolve(target.problemSlug()));
            return judge.judge(new JudgeRequest(problem, target.code()));
        } catch (RuntimeException e) {
            log.error("Judging submission {} failed", submissionId, e);
            return new JudgeResult(Verdict.SYSTEM_ERROR, null, null, JUDGE_ERROR_MESSAGE);
        }
    }
}
