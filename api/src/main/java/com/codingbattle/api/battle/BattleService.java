package com.codingbattle.api.battle;

import com.codingbattle.api.aihint.AiHintQuestion;
import com.codingbattle.api.battle.BattleMessage.BattleStarted;
import com.codingbattle.api.battle.BattleMessage.HintUsed;
import com.codingbattle.api.battle.BattleMessage.OpponentSubmitted;
import com.codingbattle.api.battle.BattleMessage.PlayerJoined;
import com.codingbattle.api.battle.BattleMessage.PlayerReady;
import com.codingbattle.api.problem.Problem;
import com.codingbattle.api.problem.ProblemRepository;
import com.codingbattle.api.problem.ProblemSummaryResponse;
import com.codingbattle.api.submission.Submission;
import com.codingbattle.api.submission.SubmissionService;
import com.codingbattle.api.submission.SubmissionStatus;
import com.codingbattle.api.submission.SubmitResponse;
import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 대결 API(BattleController)가 하는 일. 방 만들기, 들어가기, 준비, 조회, 제출, 힌트, AI 힌트의 세 트랜잭션, 나가기, 기권.
 *
 * <p>대결을 바꾸는 메서드는 모두 같은 순서로 한다({@link BattleRepository}의 설명).
 * <ol>
 *   <li>READ COMMITTED 트랜잭션을 연다.</li>
 *   <li>대결 행을 먼저 잠근다. 같은 대결에 대한 요청(두 사람이 동시에 준비를 누름 등), 채점 결과, 스케줄러가 여기서 줄을
 *       선다.</li>
 *   <li>잠근 뒤에 참가자를 읽고, 상태와 시각을 확인한 다음 바꾼다.</li>
 *   <li>소식은 커밋된 뒤에 나간다({@link BattleNotifier}).</li>
 * </ol>
 * 잠금을 쥐는 시간은 1ms도 안 된다. 1초마다 도는 확인, 채점 결과, 기권이 같은 행에서 줄을 서기 때문이다. 그래서 몇 초씩 걸리는
 * AI 힌트는 이 클래스의 트랜잭션 안에서 AI를 부르지 않는다. 요청을 적는 트랜잭션({@link #claimAiHint}), 답을 적는
 * 트랜잭션({@link #recordAiHint}), 실패를 적는 트랜잭션({@link #releaseAiHint})을 따로 두고, AI를 부르는 일은 트랜잭션이 없는
 * {@link AiHintService}가 그 사이에서 한다. 셋 모두 위의 순서대로 대결 행을 먼저 잠근다.
 *
 * <p>기권과 힌트를 연 뒤의 확인은 대결을 끝내는 임계 구역이라 지금 고른 끝내기 방법(app.battle.finish-strategy)을 따른다
 * ({@link BattleReferee}). 기본값인 비관적 락은 위의 순서 그대로다. 힌트를 적는 일 자체는 어느 방법이든 위의 순서로 한다.
 */
@Service
public class BattleService {

    private static final Logger log = LoggerFactory.getLogger(BattleService.class);

    private final BattleRepository repository;
    private final BattleReferee referee;
    private final BattleNotifier notifier;
    private final BattleClock clock;
    private final BattleProperties properties;
    private final AiHintFeature aiHints;
    private final ProblemRepository problemRepository;
    private final UserRepository userRepository;
    private final SubmissionService submissionService;
    private final InviteCodes inviteCodes = new InviteCodes();

    public BattleService(BattleRepository repository, BattleReferee referee, BattleNotifier notifier, BattleClock clock,
            BattleProperties properties, AiHintFeature aiHints, ProblemRepository problemRepository,
            UserRepository userRepository, SubmissionService submissionService) {
        this.repository = repository;
        this.referee = referee;
        this.notifier = notifier;
        this.clock = clock;
        this.properties = properties;
        this.aiHints = aiHints;
        this.problemRepository = problemRepository;
        this.userRepository = userRepository;
        this.submissionService = submissionService;
    }

    /**
     * 방을 만든다. 만든 사람이 방장(host)이 되고, 초대 코드가 정해진다.
     *
     * @param problemSlug 문제. null이면 무작위로 고른다
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BattleView create(long userId, @Nullable String problemSlug) {
        // 아직 대결 행이 없으므로 사용자 행을 먼저 잠근다(BattleRepository#lockUser의 설명).
        lockUser(userId);
        rejectIfInAnotherBattle(userId);
        Problem problem = problemSlug == null ? randomProblem() : findProblem(problemSlug);
        Instant now = clock.now();
        long battleId = inviteCodes.insertUnique(code -> repository.insert(code, problem.getId(), now));
        repository.insertParticipant(battleId, userId, true, now);
        return viewOf(findBattle(battleId), repository.findParticipants(battleId), userId, now);
    }

    /** 초대 코드로 방에 들어간다. 이미 그 방의 참가자면 아무것도 바꾸지 않고 화면만 준다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BattleView join(long userId, String inviteCode) {
        Battle battle = repository.lockByInviteCode(InviteCodes.normalize(inviteCode))
                .orElseThrow(() -> new ApiException(ErrorCode.INVITE_CODE_NOT_FOUND));
        List<Participant> participants = repository.findParticipants(battle.id());
        Instant now = clock.now();
        if (findParticipant(participants, userId) != null) {
            return viewOf(battle, participants, userId, now);
        }
        if (battle.status() != BattleStatus.WAITING) {
            throw new ApiException(ErrorCode.BATTLE_ALREADY_STARTED);
        }
        if (participants.size() >= 2) {
            throw new ApiException(ErrorCode.BATTLE_FULL);
        }
        lockUser(userId);
        rejectIfInAnotherBattle(userId);
        repository.insertParticipant(battle.id(), userId, false, now);
        participants = repository.findParticipants(battle.id());
        Participant joined = Objects.requireNonNull(findParticipant(participants, userId));
        notifier.toBattle(new PlayerJoined(battle.id(), userId, joined.nickname()));
        return viewOf(battle, participants, userId, now);
    }

    /** 대결 화면. 참가자만 볼 수 있다. 읽기만 하므로 잠그지 않는다. */
    @Transactional(readOnly = true)
    public BattleView view(long userId, long battleId) {
        // 기본 격리 수준(MySQL의 REPEATABLE READ)이라 이 트랜잭션의 SELECT는 모두 같은 때의 스냅숏을 본다. 대결, 참가자,
        // 제출을 따로 읽어도, 그사이 다른 트랜잭션이 대결을 끝내 "끝난 대결인데 성적은 예전 것" 같은 섞인 모습이 나오지 않는다.
        Battle battle = repository.find(battleId).orElseThrow(BattleService::battleNotFound);
        List<Participant> participants = repository.findParticipants(battleId);
        if (findParticipant(participants, userId) == null) {
            throw battleNotFound();
        }
        return viewOf(battle, participants, userId, clock.now());
    }

    /**
     * 준비. WAITING에서만 할 수 있다. 이미 준비했으면 아무것도 바꾸지 않는다. 두 사람이 모두 준비하면 시작 시각(지금 +
     * 카운트다운)과 종료 시각(시작 + 대결 시간)을 정하고 IN_PROGRESS로 바꾼다.
     *
     * <p>두 사람이 같은 순간에 준비를 눌러도 시작은 한 번이다. 대결 행의 잠금이 둘을 줄 세운다. 먼저 잠근 쪽은 상대가 아직
     * 준비하지 않은 것을 보고 그냥 커밋하고, 뒤의 쪽은 잠금을 얻은 뒤 앞 사람이 커밋한 준비를 보고(READ COMMITTED) 시작한다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BattleView ready(long userId, long battleId) {
        Locked locked = lockAsParticipant(battleId, userId);
        if (locked.battle().status() != BattleStatus.WAITING) {
            throw new ApiException(ErrorCode.BATTLE_ALREADY_STARTED);
        }
        Instant now = clock.now();
        List<Participant> participants = locked.participants();
        if (repository.markReady(battleId, userId) == 1) {
            notifier.toBattle(new PlayerReady(battleId, userId));
            participants = repository.findParticipants(battleId);
            if (participants.size() == 2 && participants.stream().allMatch(Participant::ready)) {
                start(locked.battle(), now);
            }
        }
        return viewOf(findBattle(battleId), participants, userId, now);
    }

    private void start(Battle battle, Instant now) {
        Instant startsAt = now.plus(properties.countdown());
        Instant endsAt = startsAt.plus(properties.duration());
        if (repository.start(battle.id(), startsAt, endsAt) == 1) {
            String problemSlug = findProblem(battle.problemId()).getSlug();
            notifier.toBattle(new BattleStarted(battle.id(), startsAt, endsAt, now, problemSlug));
        }
    }

    /**
     * 대결 제출. 진행 중이고, 시작 시각이 지났고, 종료 시각 전이고, 아직 맞히지 않았을 때만 받는다. 연습 제출과 같은
     * 방법으로 저장한다. 제출과 채점 요청(아웃박스)이 이 트랜잭션에서 함께 저장된다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SubmitResponse submit(long userId, long battleId, String code) {
        Locked locked = lockAsParticipant(battleId, userId);
        // 시각은 잠금을 얻은 뒤에 읽는다. 종료 직전의 제출과 시간 종료 확인(스케줄러)이 겹쳐도 먼저 잠근 쪽의 시각으로 판단한다.
        // 비관적 락이면 확인도 이 잠금 뒤에 줄을 서서 이 제출을 본다. 잠그지 않는 끝내기 방법은 이 제출을 못 본 채 정했더라도
        // 쓰려는 순간 이 잠금을 기다리고, 그 뒤에 다시 확인하거나(조건부 UPDATE) 아래의 version으로 알아챈다(낙관적 락). 그래서
        // "시간 안에 받은 제출인데 종료 확인은 그것을 못 봤다" 같은 끝이 커밋되지 않는다.
        Instant now = clock.now();
        requireOpenFor(locked, now);
        // 참가자면 사용자 행이 있다(battle_participants의 외래 키). 서명이 맞는 토큰인데 사용자가 없다면 DB를 초기화한 것이다.
        User user = userRepository.findById(userId).orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
        Problem problem = findProblem(locked.battle().problemId());
        Submission submission = submissionService.saveAndRequestJudging(user, problem, code, now, battleId);
        // 버전 규칙(BattleRepository): 대결 제출을 넣는 트랜잭션은 대결의 version을 올린다. 낙관적 락으로 끝내려는 쪽이 이 제출이
        // 커밋되기 전에 읽었다면 "채점 중인 제출이 없으니 시간 종료"로 정했을 수 있다. version이 바뀌었으니 그 쓰기는 0행이 되고,
        // 다시 읽어 이 제출을 본다. 올리지 않으면 종료 직전에 받은 이 제출을 무시한 TIME_UP이 커밋될 수 있다.
        repository.bumpVersion(battleId);
        notifier.toBattle(new OpponentSubmitted(
                battleId, userId, submission.getId(), now, SubmissionStatus.PENDING, null));
        return new SubmitResponse(submission.getId(), submission.getStatus());
    }

    /**
     * 다음 단계의 힌트를 연다. 제출과 같은 때(진행 중, 시작 뒤, 종료 전, 아직 맞히지 않음)만 열 수 있다. 벌점은 연 시각과 함께
     * 남겨 두었다가 점수를 매길 때 정답 제출보다 먼저 연 것만 더한다(BattleScoring#hintPenalty).
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BattleHint openHint(long userId, long battleId) {
        Locked locked = lockAsParticipant(battleId, userId);
        Instant now = clock.now();
        requireOpenFor(locked, now);
        List<String> hints = findProblem(locked.battle().problemId()).getHints();
        // 다음 글 힌트의 단계. AI 힌트는 글 힌트를 다 연 뒤에만 받으므로, AI 힌트를 받은 사람은 여기서 NO_MORE_HINTS다.
        int level = locked.me().hints().writtenCount() + 1;
        if (level > hints.size()) {
            throw new ApiException(ErrorCode.NO_MORE_HINTS);
        }
        repository.openHint(battleId, userId, level, now);
        // 버전 규칙(BattleRepository): 힌트를 적는 트랜잭션도 대결의 version을 올린다. 힌트는 이 사람이 받을 수 있는 가장 좋은
        // 점수를 올리기만 해서, 못 본 판정은 조기 종료를 미룰 뿐이다. 그래도 규칙을 하나로 두려고 올린다.
        repository.bumpVersion(battleId);
        notifier.toBattle(new HintUsed(battleId, userId, level));
        // 벌점이 늘어 이 사람이 받을 수 있는 가장 좋은 점수가 올랐다. 상대가 이미 맞혔다면 조기 종료(OPPONENT_CANNOT_WIN)
        // 조건이 지금 맞을 수 있으므로, 1초 뒤의 스케줄러를 기다리지 않고 바로 확인한다.
        referee.reviewAfterHint(battleId, now);
        return BattleHint.written(level, hints.get(level - 1), properties.hintPenaltySeconds(level));
    }

    /**
     * AI 힌트의 첫 트랜잭션: 요청을 받아 "받는 중"이라고 적고, AI에게 넘길 것을 읽는다. 커밋한 뒤 AI는 {@link AiHintService}가
     * 트랜잭션 밖에서 부른다.
     *
     * <p>대결 행을 잠근 뒤 이 순서로 확인한다. 참가자가 아니면 404(BATTLE_NOT_FOUND), AI 힌트가 꺼져 있으면 AI_HINT_DISABLED,
     * 제출과 같은 때가 아니면 제출과 같은 에러(BATTLE_NOT_STARTED, BATTLE_OVER, ALREADY_SOLVED), 글 힌트를 다 열지 않았으면
     * AI_HINT_NOT_YET, 이미 AI 힌트를 받았으면 NO_MORE_HINTS, 같은 사람의 요청이 답을 기다리는 중이면 AI_HINT_PENDING이다. 받는
     * 중 표시가 AI 제한 시간 + 30초보다 오래됐으면 AI를 기다리던 api가 죽은 것으로 보고 덮어쓴다.
     *
     * <p>표시를 적어도 대결의 version은 올리지 않는다. 버전 규칙은 끝내기 방법들이 판정에 쓰는 입력을 지키는데, 이 표시는 판정에
     * 쓰지 않는다(BattleRepository의 설명). 판정에 쓰는 AI 힌트의 시각은 답을 적을 때({@link #recordAiHint}) 적고 그때 올린다.
     *
     * @param code 참가자의 지금 코드. AI에게 넘기기만 하고 DB에는 적지 않는다
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AiHintClaim claimAiHint(long userId, long battleId, String code) {
        Locked locked = lockAsParticipant(battleId, userId);
        if (!aiHints.enabled()) {
            throw new ApiException(ErrorCode.AI_HINT_DISABLED);
        }
        Instant now = clock.now();
        requireOpenFor(locked, now);
        Problem problem = findProblem(locked.battle().problemId());
        List<String> hints = problem.getHints();
        HintOpenings opened = locked.me().hints();
        if (opened.writtenCount() < hints.size()) {
            throw new ApiException(ErrorCode.AI_HINT_NOT_YET);
        }
        if (opened.ai() != null) {
            throw new ApiException(ErrorCode.NO_MORE_HINTS);
        }
        Instant seen = locked.me().aiHintRequestedAt();
        if (seen != null && now.isBefore(seen.plus(aiHints.requestExpiry()))) {
            throw new ApiException(ErrorCode.AI_HINT_PENDING);
        }
        if (repository.markAiHintRequested(battleId, userId, now, seen) != 1) {
            // 대결 행을 잠근 채 읽은 값 그대로일 때만 적으므로 여기 올 수 없다. 와도 두 요청이 함께 AI를 부르지는 않게 거절하고,
            // 잠금의 약속이 깨졌다는 것을 알 수 있게 남긴다.
            log.warn("Battle {}: could not mark the AI hint request of user {} although the locked read allowed it; "
                    + "refusing it as pending", battleId, userId);
            throw new ApiException(ErrorCode.AI_HINT_PENDING);
        }
        if (seen != null) {
            log.warn("Battle {}: replaced the AI hint request of user {} that started at {} and never finished",
                    battleId, userId, seen);
        }
        AiHintQuestion question = new AiHintQuestion(battleId, userId, problem.getStatementMd(), problem.getTimeLimitMs(),
                problem.getMemoryMb(), hints, code,
                repository.findLatestJudgedSubmission(battleId, userId).orElse(null));
        return new AiHintClaim(battleId, userId, now, question);
    }

    /**
     * AI 힌트의 둘째 트랜잭션: AI가 준 힌트를 적는다. 연 시각은 지금(답을 받아 적는 때)이다. 요청한 때가 아니다.
     *
     * <p>AI를 기다리는 사이 대결이 바뀌었을 수 있어서, 대결 행을 다시 먼저 잠그고 다시 확인한다. 아직 진행 중이고 종료 시각
     * 전이고 맞히지 않았는지(제출과 같은 규칙), 아직 AI 힌트를 받지 않았는지, 받는 중 표시가 아직 이 요청의 것인지. 하나라도
     * 아니면 아무것도 적지 않고(벌점 없음) 이 요청의 표시만 지운 뒤 그 까닭의 에러를 던진다({@link AiHintRefusedException},
     * 롤백하지 않는다). 표시를 다음 요청이 가져갔으면 그 표시는 건드리지 않는다. 그 요청이 아직 답을 기다리고 있을 수 있다.
     *
     * <p>적으면 글 힌트처럼 version을 올리고(점수의 입력이 바뀌었다), 커밋한 뒤 HINT_USED(3단계)를 알리고, 조기 종료를 바로
     * 확인한다. AI 힌트의 벌점으로 상대가 이미 맞힌 점수를 따라잡을 수 없게 됐을 수 있다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, noRollbackFor = AiHintRefusedException.class)
    public BattleHint recordAiHint(AiHintClaim claim, String text) {
        long battleId = claim.battleId();
        long userId = claim.userId();
        Locked locked = lockAsParticipant(battleId, userId);
        Instant now = clock.now();
        ErrorCode refusal = openRefusal(locked, now);
        if (refusal == null && locked.me().hints().ai() != null) {
            // 이 요청이 너무 오래 걸리는 사이 다음 요청이 표시를 덮어쓰고 먼저 받아 적었다.
            refusal = ErrorCode.NO_MORE_HINTS;
        }
        if (refusal == null && !claim.claimedAt().equals(locked.me().aiHintRequestedAt())) {
            // 표시가 이 요청의 것이 아니다. 너무 오래 걸려 버려진 것으로 보였고 다음 요청이 그 자리를 가져갔다.
            refusal = ErrorCode.AI_HINT_FAILED;
        }
        if (refusal != null) {
            repository.clearAiHintRequest(battleId, userId, claim.claimedAt());
            log.info("Battle {}: the AI hint for user {} arrived but was not recorded ({})", battleId, userId, refusal);
            throw new AiHintRefusedException(refusal);
        }
        if (repository.openAiHint(battleId, userId, claim.claimedAt(), now, text) != 1) {
            // 대결 행을 잠근 채 바로 위에서 확인했으므로 여기 올 수 없다.
            throw new IllegalStateException("Could not record the AI hint of user " + userId + " in battle " + battleId);
        }
        // 버전 규칙(BattleRepository): 힌트를 적는 트랜잭션은 version을 올린다. 글 힌트와 같다.
        repository.bumpVersion(battleId);
        notifier.toBattle(new HintUsed(battleId, userId, HintOpenings.AI_LEVEL));
        // 글 힌트를 열 때처럼 조기 종료(OPPONENT_CANNOT_WIN)를 바로 확인한다(openHint의 설명).
        referee.reviewAfterHint(battleId, now);
        return BattleHint.ai(text, properties.aiHintPenaltySeconds());
    }

    /**
     * AI 힌트의 실패를 적는 트랜잭션: 받는 중 표시를 지운다. 아무것도 적지 않았으니 벌점도 없다. 표시가 이 요청의 것일 때만
     * 지운다. 지웠으면 true다.
     *
     * <p>참가자 행에 쓰는 일은 모두 대결 행을 쥔 뒤에 하므로(3단계의 잠금 순서) 여기서도 대결 행을 먼저 잠근다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean releaseAiHint(AiHintClaim claim) {
        repository.lock(claim.battleId());
        return repository.clearAiHintRequest(claim.battleId(), claim.userId(), claim.claimedAt()) == 1;
    }

    /**
     * 나가기. 시작하기 전(WAITING)에만 할 수 있고, 방을 닫는다(CANCELLED, 승자 없음). 이미 닫힌 방이면 아무것도 바꾸지 않고
     * 화면만 준다(같은 요청이 두 번 와도 된다).
     *
     * <p>이미 시작한 대결(카운트다운 포함, 결과를 기다리는 FINISHING도)이면 409(BATTLE_ALREADY_STARTED), 끝난 대결이면
     * 409(BATTLE_OVER)다. 기권으로 바꿔 처리하지 않는다. 대기실 화면에서 나가기를 누른 사이 상대의 준비로 대결이 시작됐을 수
     * 있는데, 그 요청을 기권으로 받으면 그 사람은 하지 않은 기권으로 진다. 기권과 주소를 나눠, 요청이 무엇을 바라는지
     * (방 닫기인지 기권인지) 서버가 잠근 뒤의 상태와 맞춰 볼 수 있게 했다. 409를 받은 화면은 대결을 다시 읽으면 카운트다운을
     * 보여 줄 수 있다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BattleView leave(long userId, long battleId) {
        Locked locked = lockAsParticipant(battleId, userId);
        Instant now = clock.now();
        switch (locked.battle().status()) {
            case WAITING -> referee.cancel(locked.battle(), now);
            case CANCELLED -> {
                // 상대가 먼저 나갔거나 같은 요청이 다시 왔다. 이미 닫힌 방이라 바꿀 것도, 다시 알릴 것도 없다.
            }
            case IN_PROGRESS, FINISHING -> throw new ApiException(ErrorCode.BATTLE_ALREADY_STARTED);
            case FINISHED -> throw new ApiException(ErrorCode.BATTLE_OVER);
        }
        return viewOf(findBattle(battleId), repository.findParticipants(battleId), userId, now);
    }

    /**
     * 기권. 진행 중(IN_PROGRESS)이고 종료 시각 전이면 대결을 끝내고 상대가 이긴다(FORFEIT). 카운트다운 중에도 할 수 있다.
     *
     * <ul>
     *   <li>시작하기 전(WAITING)이면 409(BATTLE_NOT_STARTED)다. 방을 닫는 것은 나가기({@link #leave})다.</li>
     *   <li>종료 시각부터는 409(BATTLE_OVER)다. 스케줄러가 아직 상태를 바꾸지 않아 IN_PROGRESS로 남아 있어도 그렇다. 제출,
     *       힌트와 같은 규칙이다. 시간이 끝난 대결은 심판(BattleReferee)이 종료 규칙(FinishRules)대로 끝낸다. 채점 중인
     *       제출이 있으면 FINISHING으로 기다린다. 이 규칙이 없으면 종료 시각 직후에 온 기권은 스케줄러보다 먼저 잠금을 얻으면
     *       기권으로 끝나고 늦으면 거절돼, 결과가 스케줄러의 타이밍에 따라 달라진다.</li>
     *   <li>FINISHING, FINISHED, CANCELLED에서도 409(BATTLE_OVER)다.</li>
     * </ul>
     *
     * <p>기권은 대결을 끝내는 임계 구역이라 지금 고른 끝내기 방법이 한다({@link BattleReferee#forfeit}). 비관적 락은 3단계
     * 그대로 대결 행을 잠근 뒤 시각을 읽고 위의 규칙으로 정한다. 조건부 UPDATE와 낙관적 락은 잠그지 않고 읽어 같은 규칙으로
     * 정한 뒤, 받을 조건(IN_PROGRESS이고 종료 시각 전)을 WHERE에 넣은 UPDATE로 끝낸다. 낙관적 락은 둘이 더 있다. 다시 매긴
     * 성적으로는 종료 규칙이 이미 대결을 끝낸다면(예: 시도를 다 써서 그만둔 채점 결과가 둘 다 맞힘을 남겼다, 따라잡을 수 없음이
     * 시간이 흘러 막 맞았는데 아직 확인이 돌지 않았다) 확인이 하듯 그 끝내기를 쓰고 409(BATTLE_OVER)로 답한다. 이때 던지는
     * {@link FinishedBeforeForfeitException}으로는 롤백하지 않아서(noRollbackFor) 그 끝내기가 커밋되고 종료 소식도 바로 나간다.
     * 다른 쓰기와 계속 부딪혀 시도 횟수를 다 쓰면 409(BATTLE_BUSY)로 답한다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, noRollbackFor = FinishedBeforeForfeitException.class)
    public BattleView forfeit(long userId, long battleId) {
        Instant now = referee.forfeit(battleId, userId);
        return viewOf(findBattle(battleId), repository.findParticipants(battleId), userId, now);
    }

    /** 제출과 힌트를 받을 수 있는 때인지 본다. 아니면 그 이유의 에러를 던진다. */
    private static void requireOpenFor(Locked locked, Instant now) {
        ErrorCode refusal = openRefusal(locked, now);
        if (refusal != null) {
            throw new ApiException(refusal);
        }
    }

    /**
     * 제출과 힌트를 받을 수 있는 때가 아니면 그 이유, 받을 수 있으면 null. 진행 중(IN_PROGRESS)이고, 시작 시각이 지났고, 종료
     * 시각 전이고, 아직 맞히지 않았을 때 받는다.
     */
    private static @Nullable ErrorCode openRefusal(Locked locked, Instant now) {
        Battle battle = locked.battle();
        switch (battle.status()) {
            case WAITING -> {
                return ErrorCode.BATTLE_NOT_STARTED;
            }
            case IN_PROGRESS -> {
                if (now.isBefore(Objects.requireNonNull(battle.startsAt()))) {
                    return ErrorCode.BATTLE_NOT_STARTED;
                }
                if (!now.isBefore(Objects.requireNonNull(battle.endsAt()))) {
                    return ErrorCode.BATTLE_OVER;
                }
            }
            case FINISHING, FINISHED, CANCELLED -> {
                return ErrorCode.BATTLE_OVER;
            }
        }
        return locked.me().solved() ? ErrorCode.ALREADY_SOLVED : null;
    }

    /**
     * 대결 행을 잠그고 참가자를 읽는다. 대결이 없거나 userId가 참가자가 아니면 404다. 참가자가 아닌 사람에게는 대결이
     * 있는지조차 알려 주지 않는다.
     */
    private Locked lockAsParticipant(long battleId, long userId) {
        Battle battle = repository.lock(battleId).orElseThrow(BattleService::battleNotFound);
        List<Participant> participants = repository.findParticipants(battleId);
        Participant me = findParticipant(participants, userId);
        if (me == null) {
            throw battleNotFound();
        }
        return new Locked(battle, participants, me);
    }

    private void lockUser(long userId) {
        // 서명이 맞는 토큰이라도 그사이 DB를 초기화했다면 사용자가 없다. 이때는 다시 로그인하게 한다(/api/me와 같다).
        if (!repository.lockUser(userId)) {
            throw new ApiException(ErrorCode.UNAUTHORIZED);
        }
    }

    private void rejectIfInAnotherBattle(long userId) {
        repository.findActiveBattleIdOf(userId).ifPresent(battleId -> {
            throw new ApiException(ErrorCode.ALREADY_IN_BATTLE, Map.of("battleId", battleId));
        });
    }

    private Problem randomProblem() {
        List<Problem> problems = problemRepository.findAllByOrderBySlugAsc();
        if (problems.isEmpty()) {
            throw new ApiException(ErrorCode.PROBLEM_NOT_FOUND);
        }
        return problems.get(ThreadLocalRandom.current().nextInt(problems.size()));
    }

    private Problem findProblem(String slug) {
        return problemRepository.findBySlug(slug).orElseThrow(() -> new ApiException(ErrorCode.PROBLEM_NOT_FOUND));
    }

    private Problem findProblem(long problemId) {
        // battles.problem_id는 외래 키라서 문제는 늘 있다.
        return problemRepository.findById(problemId)
                .orElseThrow(() -> new IllegalStateException("Problem " + problemId + " of a battle is missing"));
    }

    private Battle findBattle(long battleId) {
        return repository.find(battleId).orElseThrow(BattleService::battleNotFound);
    }

    private BattleView viewOf(Battle battle, List<Participant> participants, long userId, Instant now) {
        Participant me = Objects.requireNonNull(findParticipant(participants, userId));
        Participant opponent = opponentOf(participants, userId);
        Problem problem = findProblem(battle.problemId());
        List<String> hints = problem.getHints();
        List<BattleSubmission> submissions = repository.findSubmissions(battle.id());
        List<BattleView.MySubmission> mySubmissions = submissions.stream()
                .filter(submission -> submission.userId() == userId)
                .sorted(BattleScoring.SUBMISSION_ORDER)
                .map(BattleView.MySubmission::from)
                .toList();
        List<BattleView.OpponentSubmission> opponentSubmissions = submissions.stream()
                .filter(submission -> submission.userId() != userId)
                .sorted(BattleScoring.SUBMISSION_ORDER)
                .map(BattleView.OpponentSubmission::from)
                .toList();
        List<BattleHint> myHints = new ArrayList<>();
        for (int level = 1; level <= me.hints().writtenCount(); level++) {
            // 대결 중에 문제 폴더에서 힌트를 지우고 api를 다시 띄웠다면 연 힌트의 본문이 없을 수 있다. 그때는 빈 본문을 보낸다.
            String text = level <= hints.size() ? hints.get(level - 1) : "";
            myHints.add(BattleHint.written(level, text, properties.hintPenaltySeconds(level)));
        }
        if (me.hints().ai() != null) {
            // AI 힌트의 글은 연 사람의 화면에만 넣는다. 상대의 화면에는 연 힌트 수(hintsUsed)만 보인다.
            String text = repository.findAiHintText(battle.id(), userId).orElse("");
            myHints.add(BattleHint.ai(text, properties.aiHintPenaltySeconds()));
        }
        BattleView.Rules rules = new BattleView.Rules(
                properties.durationSeconds(),
                properties.countdownSeconds(),
                properties.wrongPenaltySeconds(),
                properties.hintPenaltySeconds(),
                hints.size(),
                aiHints.enabled(),
                properties.aiHintPenaltySeconds());
        boolean over = battle.status() == BattleStatus.FINISHED || battle.status() == BattleStatus.CANCELLED;
        BattleView.Result result = over
                ? new BattleView.Result(battle.winnerUserId(), Objects.requireNonNull(battle.finishReason()),
                        Objects.requireNonNull(battle.finishedAt()))
                : null;
        return new BattleView(
                battle.id(),
                battle.inviteCode(),
                battle.status(),
                ProblemSummaryResponse.from(problem),
                battle.startsAt(),
                battle.endsAt(),
                now,
                rules,
                ParticipantView.from(me),
                opponent == null ? null : ParticipantView.from(opponent),
                mySubmissions,
                opponentSubmissions,
                List.copyOf(myHints),
                pendingAiHintRequest(me, now),
                result);
    }

    /**
     * 내 AI 힌트 요청이 답을 기다리는 중이면 그 요청이 시작한 시각, 아니면 null. 버려진 표시(AI 제한 시간 + 30초가 지났다)는
     * 다음 요청이 덮어쓸 수 있으므로 기다리는 중으로 보여 주지 않는다.
     */
    private @Nullable Instant pendingAiHintRequest(Participant me, Instant now) {
        Instant requestedAt = me.aiHintRequestedAt();
        if (requestedAt == null || me.hints().ai() != null || !now.isBefore(requestedAt.plus(aiHints.requestExpiry()))) {
            return null;
        }
        return requestedAt;
    }

    private static @Nullable Participant findParticipant(List<Participant> participants, long userId) {
        return participants.stream().filter(participant -> participant.userId() == userId).findFirst().orElse(null);
    }

    private static @Nullable Participant opponentOf(List<Participant> participants, long userId) {
        return participants.stream().filter(participant -> participant.userId() != userId).findFirst().orElse(null);
    }

    private static ApiException battleNotFound() {
        return new ApiException(ErrorCode.BATTLE_NOT_FOUND);
    }

    /** 잠근 대결과 그 참가자들, 그중 요청한 사람. */
    private record Locked(Battle battle, List<Participant> participants, Participant me) {
    }
}
