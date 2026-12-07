package com.codingbattle.api.submission;

import com.codingbattle.api.outbox.OutboxEventType;
import com.codingbattle.api.outbox.OutboxRepository;
import com.codingbattle.api.problem.Problem;
import com.codingbattle.api.problem.ProblemRepository;
import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserRepository;
import com.codingbattle.common.judge.JudgeRequestMessage;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SubmissionService {

    /** 제출 목록은 최근 것부터 이만큼만 준다. */
    static final int RECENT_LIMIT = 20;

    private final SubmissionRepository submissionRepository;
    private final ProblemRepository problemRepository;
    private final UserRepository userRepository;
    private final OutboxRepository outboxRepository;
    private final ActiveBattleLookup activeBattleLookup;

    public SubmissionService(
            SubmissionRepository submissionRepository,
            ProblemRepository problemRepository,
            UserRepository userRepository,
            OutboxRepository outboxRepository,
            ActiveBattleLookup activeBattleLookup) {
        this.submissionRepository = submissionRepository;
        this.problemRepository = problemRepository;
        this.userRepository = userRepository;
        this.outboxRepository = outboxRepository;
        this.activeBattleLookup = activeBattleLookup;
    }

    /**
     * 연습 제출. 제출을 PENDING으로 저장하고 채점 요청을 아웃박스에 적는다({@link #saveAndRequestJudging}).
     *
     * <p>끝나지 않은 대결(WAITING, IN_PROGRESS, FINISHING)의 참가자에게는 어느 문제의 연습 제출도 받지 않는다
     * ({@link ErrorCode#PRACTICE_SUBMISSIONS_LOCKED}, 그 대결의 battleId를 싣는다). 연습 문제는 대결과 같은 문제라서, 연습
     * 화면에서 먼저 내 보고 맞은 코드만 대결에 내면 틀린 제출의 벌점을 피해 가기 때문이다. 이 순서로 본다. 사용자가 없으면
     * 401(UNAUTHORIZED), 문제가 없으면 404(PROBLEM_NOT_FOUND), 그다음이 잠금(409)이다. 잠겨 있으면 아무것도 저장하지 않는다
     * (제출도, 채점 요청도). 본문의 크기(413)와 검사(400)는 이 메서드에 오기 전에 끝난다(SubmissionController).
     *
     * <p>대결 제출(battle.BattleService)은 이 메서드를 거치지 않고 {@link #saveAndRequestJudging}을 바로 부르므로 이 잠금과
     * 상관없다. 참여 중인지는 {@link ActiveBattleLookup}으로 묻는다. 이 패키지가 battle을 모르게 하려는 것이다.
     */
    @Transactional
    public SubmitResponse submit(long userId, SubmitRequest request) {
        // 서명이 맞는 토큰이라도 그사이 DB를 초기화했다면 사용자가 없다. 이때는 다시 로그인하게 한다(/api/me와 같다).
        User user = userRepository.findById(userId).orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
        Problem problem = findProblem(request.problemSlug());
        // 잠그지 않고 읽는다(연습 힌트의 잠금과 같다). 같은 사람의 방 만들기나 들어가기와 겹치면 이 제출이 들어갈 수 있지만,
        // 그것은 들어가기 바로 전에 낸 제출과 같다. 들어가기 전에 낸 연습 제출은 막지 않으므로(채점되고 결과도 본다) 사용자
        // 행을 잠가 줄 세울 까닭이 없다.
        activeBattleLookup.activeBattleIdOf(userId).ifPresent(battleId -> {
            throw new ApiException(ErrorCode.PRACTICE_SUBMISSIONS_LOCKED, Map.of("battleId", battleId));
        });
        Submission submission = saveAndRequestJudging(user, problem, request.code(), Instant.now(), null);
        return new SubmitResponse(submission.getId(), submission.getStatus());
    }

    /**
     * 제출을 PENDING으로 저장하고, 같은 트랜잭션에서 채점 요청을 아웃박스에 적는다. 둘은 함께 커밋되거나 함께 롤백되므로
     * "저장됐는데 채점 요청은 없는 제출"도, "없는 제출에 대한 채점 요청"도 생기지 않는다. RabbitMQ로 보내는 일은 커밋한
     * 뒤에 아웃박스 릴레이(outbox.OutboxRelay)가 한다.
     *
     * <p>연습 제출({@link #submit})과 대결 제출(battle.BattleService)이 함께 쓴다. 대결 제출은 대결 행을 잠근 트랜잭션 안에서
     * 상태와 시간을 확인한 뒤 이 메서드로 저장한다. 그래서 부르는 쪽의 트랜잭션 안에서만 돌게 한다(MANDATORY). 트랜잭션 밖에서
     * 부르면 예외가 난다.
     *
     * @param submittedAt 제출 시각. 대결 제출은 점수가 이 시각으로 매겨지므로 대결이 쓰는 시계(Clock)의 값을 넘긴다
     * @param battleId    대결에서 낸 제출이면 그 대결의 id. 연습 제출이면 null
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Submission saveAndRequestJudging(
            User user, Problem problem, String code, Instant submittedAt, @Nullable Long battleId) {
        Submission submission = submissionRepository.save(new Submission(user, problem, code, submittedAt, battleId));
        // 워커는 DB를 보지 않으므로 채점에 필요한 것을 모두 담는다. testsetHash는 api가 시작할 때 problems/에서 읽어 둔
        // 값이다. 워커는 자기가 읽은 문제 폴더의 해시와 다르면(그사이 테스트케이스가 바뀌었으면) 채점하지 않는다.
        JudgeRequestMessage judgeRequest = new JudgeRequestMessage(
                submission.getId(), problem.getSlug(), problem.getTestsetHash(), submission.getCode());
        outboxRepository.append(OutboxEventType.JUDGE_REQUESTED, submission.getId(), judgeRequest, submittedAt);
        return submission;
    }

    /** 내 제출 하나. 남의 제출은 있어도 404로 답해서, 그 번호의 제출이 있는지조차 알려 주지 않는다. */
    @Transactional(readOnly = true)
    public SubmissionDetailResponse get(long userId, long submissionId) {
        return submissionRepository.findByIdAndUserId(submissionId, userId)
                .map(SubmissionDetailResponse::from)
                .orElseThrow(() -> new ApiException(ErrorCode.SUBMISSION_NOT_FOUND));
    }

    /**
     * 내가 이 문제에 낸 연습 제출을 최근 것부터 {@value #RECENT_LIMIT}개까지. 대결에서 낸 제출은 넣지 않는다. 문제 화면은 이
     * 목록의 마지막 제출이 끝나기를 기다리는 동안 새 제출을 받지 않으므로, 대결에서 채점 중인 제출이 섞이면 연습 화면이 막힌다.
     */
    @Transactional(readOnly = true)
    public List<SubmissionSummaryResponse> list(long userId, String problemSlug) {
        Problem problem = findProblem(problemSlug);
        return submissionRepository.findRecentSummaries(userId, problem.getId(), Limit.of(RECENT_LIMIT));
    }

    private Problem findProblem(String slug) {
        return problemRepository.findBySlug(slug).orElseThrow(() -> new ApiException(ErrorCode.PROBLEM_NOT_FOUND));
    }
}
