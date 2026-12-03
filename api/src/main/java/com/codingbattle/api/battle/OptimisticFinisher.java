package com.codingbattle.api.battle;

import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 낙관적 락. "정하고, 그사이 아무도 바꾸지 않았을 때만 쓴다."
 *
 * <ol>
 *   <li>대결을 version과 함께 잠그지 않고 읽고, 참가자와 제출도 잠그지 않고 읽어 정한다(READ COMMITTED). 쓸 것이 없으면 1초마다
 *       도는 확인과 힌트를 연 뒤의 확인은 그대로 끝난다. 채점 결과는 쓸 것이 없어 보여도 다음 단계로 간다
 *       ({@link #reviewResult}).</li>
 *   <li>{@code ..., version = version + 1 WHERE id = ? AND version = 읽은 값}으로 쓴다. 3단계의 상태 조건도 그대로 둔다. 바꿀
 *       것이 없는 채점 결과는 version만 올린다. 1행이면 읽은 뒤로 version을 올리는 변화(상태, 새 제출, 힌트, 성적, 다른 채점
 *       결과)가 없었다는 뜻이고, 같은 트랜잭션에서 성적을 적는다.</li>
 *   <li>0행이면 충돌이다. 그사이 누가 version을 올렸다. 쉬지 않고 바로 다시 읽고 다시 정한다(까닭은 {@link #retryAfterConflict}).
 *       app.battle.optimistic-max-attempts(기본 5)번까지 해 보고, 다 쓰면 예외 없이 그만둔다. 1초마다 도는 확인이 다시 본다.
 *       기권은 다음 확인이 대신 해 주지 않으므로 409(BATTLE_BUSY)로 답한다.</li>
 * </ol>
 *
 * <p>이 방법은 "대결에 딸린 것을 바꾸는 쪽은 모두 version을 올린다"는 약속에 기댄다({@link BattleRepository}의 버전 규칙).
 * 특히 제출이 올려야 한다. 종료 시각 직전에 받은 제출의 트랜잭션이 아직 커밋하지 않았을 때 읽으면 그 제출은 보이지 않고,
 * "채점 중인 제출이 없으니 시간 종료"로 정하게 된다. 이 쓰기는 제출이 잡은 행의 잠금을 기다렸다가, 제출이 커밋되며 올린
 * version을 보고 0행이 된다. 다시 읽으면 그 제출이 보여 FINISHING으로 바꾼다. 제출이 version을 올리지 않으면 이 쓰기는 1행을
 * 바꿔 시간 안에 받은 제출을 무시한 TIME_UP이 된다(테스트에만 있는 NAIVE_OPTIMISTIC의 제출이 그렇다). 채점 결과가 바꿀 것이
 * 없어 보여도 version을 쓰는 것도 같은 약속이다. 제출이 DONE이 되는 문장은 version을 올리지 않으므로, 같은 대결의 결과 둘이
 * 서로를 채점 중으로 보고 쓰지 않으면 아무도 둘 다를 보지 못한다(BattleFinisher#reviewResult의 예).
 *
 * <p>그만두는 것의 대가: 채점 결과의 트랜잭션에서 그만두면 결과(DONE)는 커밋되지만 그 결과로 바뀐 성적과 끝내기는 다음
 * 확인(최대 1초 뒤)까지 미뤄진다. 그 틈에 온 기권은 성적을 다시 매겨 보고, 규칙이 이미 대결을 끝낸다면 그 끝내기를 쓰고
 * 거절한다({@link #forfeit}). 채점 결과를 받는 쪽은 충돌로 예외를 던지지 않는다. 던지면 결과까지 롤백되고 같은 메시지가 다시
 * 배달되며, 같은 이유로 또 실패할 수 있기 때문이다(2단계에서 배운 것).
 */
@Component
class OptimisticFinisher extends BattleFinisher {

    private final int maxAttempts;

    @Autowired
    OptimisticFinisher(BattleRepository repository, BattleNotifier notifier, BattleClock clock,
            BattleProperties properties, FinishStats stats) {
        this(repository, notifier, clock, properties, stats, properties.optimisticMaxAttempts());
    }

    /** 시도 횟수를 따로 정한다. 테스트가 "시도를 다 쓰면 그만둔다"를 확인할 때 쓴다. */
    OptimisticFinisher(BattleRepository repository, BattleNotifier notifier, BattleClock clock,
            BattleProperties properties, FinishStats stats, int maxAttempts) {
        super(repository, notifier, clock, properties, stats);
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1, got " + maxAttempts);
        }
        this.maxAttempts = maxAttempts;
    }

    @Override
    String name() {
        return FinishStrategy.OPTIMISTIC.name();
    }

    @Override
    Optional<Battle> load(long battleId) {
        return repository.find(battleId);
    }

    /** 1초마다 도는 확인과 힌트를 연 뒤의 확인. 바꿀 것이 없으면 아무것도 쓰지 않는다(BattleFinisher#review). */
    @Override
    void review(Battle battle, Instant now) {
        review(battle, now, false);
    }

    /**
     * 채점 결과의 확인. 바꿀 것이 없어 보여도 version을 비교해 올린다({@link BattleRepository#touch(long, long)}). 같은 대결의
     * 다른 결과가 그사이 커밋했다면 0행이라 다시 읽고, 그 결과까지 보고 정한다(BattleFinisher#reviewResult의 예).
     */
    @Override
    void reviewResult(Battle battle, Instant now) {
        review(battle, now, true);
    }

    /** @param writeAnyway 바꿀 것이 없어 보여도 version을 쓰는지. 채점 결과만 그렇다 */
    private void review(Battle battle, Instant now, boolean writeAnyway) {
        Battle observed = battle;
        Instant decidedAt = now;
        for (int attempt = 1; ; attempt++) {
            Ruling ruling = rule(observed, decidedAt);
            if (ruling.changesNothing() && !writeAnyway) {
                return;
            }
            if (write(ruling) == 1) {
                // 읽은 뒤로 대결이 바뀌지 않았다. 같은 트랜잭션에서 성적을 적고, 끝냈으면 소식을 건다.
                record(ruling);
                FinishRules.Finish finish = ruling.finish();
                if (finish != null) {
                    announceFinished(observed.id(), finish.reason(), finish.winnerUserId());
                } else if (ruling.startsFinishing()) {
                    logOutOfTime(observed.id());
                }
                return;
            }
            if (!retryAfterConflict(attempt)) {
                log.info("Battle {} kept changing over {} attempt(s); giving up, the next check reviews it again",
                        observed.id(), attempt);
                return;
            }
            observed = repository.find(observed.id()).orElse(null);
            if (observed == null || !observed.status().isRunning()) {
                return; // 그사이 끝났다. 끝난 대결의 성적과 승자는 바꾸지 않는다.
            }
            decidedAt = clock.now();
        }
    }

    /**
     * 판정을 읽은 version일 때만 쓴다. 바꾼 행 수를 돌려준다. 성적만 바뀐 판정과 바꿀 것이 없는 채점 결과도 대결 행을 version
     * 조건으로 바꾼다. 그사이 대결이 끝났거나 다른 쪽이 더 새 성적을 적었으면 0행이 되어, 낡은 성적으로 덮어쓰거나 끝난 대결의
     * 성적을 고치지 않는다.
     */
    private int write(Ruling ruling) {
        Battle battle = ruling.battle();
        FinishRules.Finish finish = ruling.finish();
        if (finish != null) {
            return repository.finish(battle.id(), finish.winnerUserId(), finish.reason(), ruling.now(), battle.version());
        }
        if (ruling.startsFinishing()) {
            return repository.startFinishing(battle.id(), battle.version());
        }
        return repository.touch(battle.id(), battle.version());
    }

    @Override
    Instant forfeit(long battleId, long userId) {
        for (int attempt = 1; ; attempt++) {
            Battle battle = repository.find(battleId).orElseThrow(BattleFinisher::battleNotFound);
            List<Participant> participants = participantsOf(battleId, userId);
            Instant now = clock.now();
            Long winner = forfeitWinner(battle, participants, userId, now);
            // 성적을 다시 매긴다. 앞선 채점 결과의 트랜잭션이 시도를 다 써서 그만뒀다면, 그 결과(DONE)는 성적 없이 커밋됐다.
            Ruling ruling = rule(battle, now);
            FinishRules.Finish due = ruling.finish();
            if (due != null) {
                // 다시 매긴 성적으로는 규칙이 이미 대결을 끝낸다. 예: 그만둔 결과가 두 번째 정답이라 둘 다 맞혔다. 따라잡을 수
                // 없음이 시간이 흘러 막 맞았는데 아직 확인이 돌지 않은 1초 안쪽의 틈도 그렇다. 여기서 기권을 받으면 어떤 직렬
                // 순서로도 나오지 않는 끝이 될 수 있다(그 결과가 반영된 순서라면 그때 끝나 기권은 거절됐어야 한다). 그래서 확인이
                // 하듯 그 끝내기를 version 조건으로 쓰고, 커밋한 뒤 BATTLE_OVER로 답한다(확인이 기권보다 먼저인 순서). 쓰지 않고
                // 거절만 하면 그 거절을 받쳐 줄 끝이 없다. 따라잡을 수 없음은 진 사람이 새로 내면 풀리므로, 그 뒤의 확인은 끝내지
                // 않고 같은 기권이 받아들여진다. 비관적 락과 조건부 UPDATE는 이 틈의 기권을 받는다(기권이 확인보다 먼저인 순서).
                // 둘 다 맞는 직렬 순서다.
                if (write(ruling) == 1) {
                    record(ruling);
                    announceFinished(battleId, due.reason(), due.winnerUserId());
                    throw new FinishedBeforeForfeitException(); // BattleService#forfeit는 이 예외로 롤백하지 않는다
                }
            } else if (repository.forfeit(battleId, winner, now, battle.version()) == 1) {
                // 읽은 version 그대로다. 다시 매긴 성적을 지금 것으로 적는다(그만둔 결과의 성적이 여기서 적힌다).
                record(ruling);
                announceFinished(battleId, FinishReason.FORFEIT, winner);
                return now;
            }
            // 0행: 그사이 누가 version을 올렸다(예: 진 사람의 제출). 다시 읽고 다시 정한다.
            if (!retryAfterConflict(attempt)) {
                // 기권은 다음 확인이 대신 해 주지 않는다. 받지 못했다고 답하고, 화면이 다시 보내게 한다.
                throw new ApiException(ErrorCode.BATTLE_BUSY);
            }
        }
    }

    /**
     * 충돌(0행)을 세고 다시 해 볼지 정한다. 시도를 다 썼으면 그만둔다(false). 다시 할 때 쉬지 않는다.
     *
     * <p>왜 쉬지 않나. 다시 하는 곳은 부르는 쪽의 트랜잭션 안이다. READ COMMITTED라 다시 읽으면 마지막으로 커밋된 것을 보고,
     * version을 비교한 UPDATE가 0행이었다는 것은 다른 쓰기가 이미 커밋했다는 뜻이다. 그 쓰기를 기다렸다가 0행이 됐다면 InnoDB는
     * 이 행의 잠금을 커밋까지 쥔다(MySQL 8.4.13에서 쟀다). 그러면 다음 시도와 부딪힐 쓰기가 없다(모두 이 잠금 뒤에 줄을 선다).
     * 이때 쉬면 줄을 선 요청을 모두 그만큼 붙잡아 둘 뿐이다. 처음 구현은 무작위로 조금 쉬었는데, 쉬는 줄만 빼자 S2의 판당 행
     * 잠금 시간이 176ms에서 42ms로 줄었다(ADR 0001). 기다리지 않고 0행이 됐다면 쥔 것이 없으니 바로 다시 해도 싸다. 시도 횟수가
     * 끝없이 도는 것을 막는다.
     */
    private boolean retryAfterConflict(int attempt) {
        stats.optimisticConflict();
        if (attempt >= maxAttempts) {
            stats.optimisticGiveUp();
            return false;
        }
        stats.optimisticRetry();
        return true;
    }
}
