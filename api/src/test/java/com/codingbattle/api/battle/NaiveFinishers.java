package com.codingbattle.api.battle;

import com.codingbattle.api.problem.Problem;
import com.codingbattle.api.problem.ProblemRepository;
import com.codingbattle.api.submission.Submission;
import com.codingbattle.api.submission.SubmissionService;
import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserRepository;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 테스트에만 있는 순진한 방법들. 동시성 테스트와 실험이 "이 단계를 빼면 틀린다"를 보이려고 쓴다. application.yml로는 고를 수
 * 없고, 테스트가 {@link BattleFinishers#use(BattleFinisher)}로만 넣는다.
 *
 * <ul>
 *   <li>NAIVE_CONDITIONAL({@link NaiveConditionalFinisher}): 조건부 UPDATE에서 확인 단계를 뺀 것. 잠그지 않고 읽어 정하고,
 *       상태만 조건으로 건 UPDATE가 1행이면 그대로 커밋한다.</li>
 *   <li>NAIVE_OPTIMISTIC: 끝내는 쪽은 진짜 낙관적 락({@link OptimisticFinisher})이고, 제출이 version을 올리지 않는다
 *       ({@link #submitWithoutVersionBump}). 운영 코드에 손대지 않고 만들 수 있어서 제출 쪽을 테스트가 대신 한다.</li>
 *   <li>NAIVE_RESULT({@link NaiveResultFinisher}): 진짜 조건부 UPDATE인데, 채점 결과도 1초마다 도는 확인처럼 바꿀 것이 없어
 *       보이면 대결 행을 잡지 않고 커밋한다. 4단계를 처음 짰을 때의 조건부 UPDATE가 이랬다(낙관적 락도 같았다).</li>
 * </ul>
 * 앞의 둘은 종료 직전에 받은 제출을 무시하고 시간 종료(TIME_UP)로 끝낼 수 있다. NAIVE_RESULT는 같은 대결의 채점 결과 둘이
 * 겹치면 둘 다 상대를 채점 중으로 본 채 커밋해서 끝낼 때를 놓치고, 그 틈에 온 기권이 낡은 성적으로 대결을 굳힌다
 * (BattleFinishRaceTest가 매번 그렇게 되는 것을 본다).
 */
final class NaiveFinishers {

    private NaiveFinishers() {
    }

    /**
     * 채점 결과도 확인처럼 하는 조건부 UPDATE. {@link ConditionalFinisher}와 같은데 {@link BattleFinisher#reviewResult}가
     * {@link BattleFinisher#review}다. 결과의 판정이 "바꿀 것이 없다"면(예: 앞의 제출이 아직 채점 중이라 AC를 셀 수 없다, CE나
     * SYSTEM_ERROR라 벌점이 없다) 대결 행을 잡지 않고 커밋한다. 결과 둘이 서로를 채점 중으로 보면 둘은 같은 행으로 줄을 서지
     * 않고, 아무도 둘 다를 보지 못한다.
     */
    static final class NaiveResultFinisher extends ConditionalFinisher {

        NaiveResultFinisher(BattleRepository repository, BattleNotifier notifier, BattleClock clock,
                BattleProperties properties, FinishStats stats) {
            super(repository, notifier, clock, properties, stats);
        }

        @Override
        String name() {
            return "NAIVE_RESULT";
        }

        @Override
        void reviewResult(Battle battle, Instant now) {
            review(battle, now);
        }
    }

    /**
     * 확인 단계가 없는 조건부 UPDATE. 잡기 전에 읽은 것이 낡았어도 그대로 쓴다. 성적만 바뀌면 행을 잡지도 않고 적는다.
     */
    static final class NaiveConditionalFinisher extends BattleFinisher {

        NaiveConditionalFinisher(BattleRepository repository, BattleNotifier notifier, BattleClock clock,
                BattleProperties properties, FinishStats stats) {
            super(repository, notifier, clock, properties, stats);
        }

        @Override
        String name() {
            return "NAIVE_CONDITIONAL";
        }

        @Override
        Optional<Battle> load(long battleId) {
            return repository.find(battleId);
        }

        @Override
        void review(Battle battle, Instant now) {
            Ruling ruling = rule(battle, now);
            FinishRules.Finish finish = ruling.finish();
            if (finish != null) {
                if (repository.finish(battle.id(), finish.winnerUserId(), finish.reason(), now) == 1) {
                    record(ruling);
                    announceFinished(battle.id(), finish.reason(), finish.winnerUserId());
                }
            } else if (ruling.startsFinishing()) {
                if (repository.startFinishing(battle.id()) == 1) {
                    record(ruling);
                    logOutOfTime(battle.id());
                }
            } else {
                record(ruling);
            }
        }

        @Override
        Instant forfeit(long battleId, long userId) {
            Battle battle = repository.find(battleId).orElseThrow(BattleFinisher::battleNotFound);
            List<Participant> participants = participantsOf(battleId, userId);
            Instant now = clock.now();
            Long winner = forfeitWinner(battle, participants, userId, now);
            if (repository.forfeit(battleId, winner, now) != 1) {
                throw new ApiException(ErrorCode.BATTLE_OVER);
            }
            announceFinished(battleId, FinishReason.FORFEIT, winner);
            return now;
        }
    }

    /**
     * BattleService#submit에서 version 올리기만 뺀 제출. 대결 행을 먼저 잠그고(3단계의 규칙), 진행 중이고 시작과 종료 사이인지
     * 확인한 뒤 제출과 채점 요청(아웃박스)을 저장한다. 부르는 쪽의 트랜잭션(READ COMMITTED) 안에서 불러야 한다.
     *
     * @return 저장한 제출의 id
     */
    static long submitWithoutVersionBump(BattleRepository repository, BattleClock clock, UserRepository userRepository,
            ProblemRepository problemRepository, SubmissionService submissionService, long userId, long battleId,
            String code) {
        Battle battle = repository.lock(battleId).orElseThrow();
        Instant now = clock.now();
        if (battle.status() != BattleStatus.IN_PROGRESS
                || now.isBefore(Objects.requireNonNull(battle.startsAt()))
                || !now.isBefore(Objects.requireNonNull(battle.endsAt()))) {
            throw new ApiException(ErrorCode.BATTLE_OVER);
        }
        User user = userRepository.findById(userId).orElseThrow();
        Problem problem = problemRepository.findById(battle.problemId()).orElseThrow();
        Submission submission = submissionService.saveAndRequestJudging(user, problem, code, now, battleId);
        return submission.getId();
    }
}
