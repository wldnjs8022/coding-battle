package com.codingbattle.api.submission;

import com.codingbattle.api.problem.Problem;
import com.codingbattle.api.problem.ProblemRepository;
import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserRepository;
import java.time.Instant;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SubmissionService {

    /** 제출 목록은 최근 것부터 이만큼만 준다. */
    static final int RECENT_LIMIT = 20;

    private final SubmissionRepository submissionRepository;
    private final ProblemRepository problemRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;

    public SubmissionService(
            SubmissionRepository submissionRepository,
            ProblemRepository problemRepository,
            UserRepository userRepository,
            ApplicationEventPublisher eventPublisher) {
        this.submissionRepository = submissionRepository;
        this.problemRepository = problemRepository;
        this.userRepository = userRepository;
        this.eventPublisher = eventPublisher;
    }

    /**
     * 제출을 PENDING으로 저장한다. 채점은 이 트랜잭션이 커밋된 다음에 {@link JudgeQueue}가 채점 스레드에 넘긴다.
     */
    @Transactional
    public SubmitResponse submit(long userId, SubmitRequest request) {
        // 서명이 맞는 토큰이라도 그사이 DB를 초기화했다면 사용자가 없다. 이때는 다시 로그인하게 한다(/api/me와 같다).
        User user = userRepository.findById(userId).orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
        Problem problem = findProblem(request.problemSlug());
        Submission submission = submissionRepository.save(new Submission(user, problem, request.code(), Instant.now()));
        eventPublisher.publishEvent(new SubmissionCreatedEvent(submission.getId()));
        return new SubmitResponse(submission.getId(), submission.getStatus());
    }

    /** 내 제출 하나. 남의 제출은 있어도 404로 답해서, 그 번호의 제출이 있는지조차 알려 주지 않는다. */
    @Transactional(readOnly = true)
    public SubmissionDetailResponse get(long userId, long submissionId) {
        return submissionRepository.findByIdAndUserId(submissionId, userId)
                .map(SubmissionDetailResponse::from)
                .orElseThrow(() -> new ApiException(ErrorCode.SUBMISSION_NOT_FOUND));
    }

    /** 내가 이 문제에 낸 제출을 최근 것부터 {@value #RECENT_LIMIT}개까지. */
    @Transactional(readOnly = true)
    public List<SubmissionSummaryResponse> list(long userId, String problemSlug) {
        Problem problem = findProblem(problemSlug);
        return submissionRepository.findRecentSummaries(userId, problem.getId(), Limit.of(RECENT_LIMIT));
    }

    private Problem findProblem(String slug) {
        return problemRepository.findBySlug(slug).orElseThrow(() -> new ApiException(ErrorCode.PROBLEM_NOT_FOUND));
    }
}
