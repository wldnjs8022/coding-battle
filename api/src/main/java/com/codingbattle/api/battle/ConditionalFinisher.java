package com.codingbattle.api.battle;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 조건부 UPDATE. "잠그지 않고 정하고, 조건부 UPDATE로 잡고, 잡은 뒤 확인한다."
 *
 * <ol>
 *   <li>잠그지 않고 읽어 정한다(READ COMMITTED). 쓸 것이 없으면 1초마다 도는 확인과 힌트를 연 뒤의 확인은 아무것도 잠그지 않고
 *       끝난다. 채점 결과는 쓸 것이 없어 보여도 다음 단계로 간다({@link #reviewResult}).</li>
 *   <li>정한 상태 변화의 조건부 UPDATE로 대결 행을 잡는다. 끝내기는 {@code status = 읽은 상태}
 *       ({@link BattleRepository#finishFrom}), FINISHING은 {@code status = 'IN_PROGRESS'}, 기권은
 *       {@code status = 'IN_PROGRESS' AND ends_at > 지금}일 때만 바꾼다. 상태는 그대로 두고 성적만 고칠 때와, 채점 결과라서 바꿀
 *       것이 없어도 잡을 때는 진행 중일 때만 version을 올린다({@link BattleRepository#touch}). 이 UPDATE가 이 방법이 대결 행에
 *       거는 유일한 잠금이다.</li>
 *   <li>0행이면 그사이 다른 트랜잭션이 상태를 바꿨다. 한 번 다시 읽고 지금 있는 것으로 다시 한다.</li>
 *   <li>1행이면 이제 대결 행의 잠금을 쥐었다. 판단을 다시 읽고 확인하고, 다르면 커밋하기 전에 같은 트랜잭션에서 고친다.</li>
 * </ol>
 *
 * <p>확인이 왜 필요한가. 종료 시각 직전(endsAt - 1ms)에 받은 제출이 있다. 제출하는 트랜잭션은 대결 행을 잠근 채 제출을 넣고
 * 아직 커밋하지 않았다. 그사이 종료 시각이 되어 스케줄러가 잠그지 않고 읽으면 그 제출은 보이지 않는다(커밋 전). 그래서
 * "채점 중인 제출이 없으니 시간 종료(TIME_UP)"로 정하고 끝내기 UPDATE를 보낸다. 이 UPDATE는 제출의 잠금을 기다렸다가, 제출이
 * 커밋된 뒤의 행을 다시 보고 1행을 바꾼다. 제출은 상태를 바꾸지 않으므로 상태 조건으로는 이 경우를 걸러 낼 수 없다. 확인하지
 * 않으면 시간 안에 받은 제출을 무시한 TIME_UP이 커밋된다(테스트에만 있는 NAIVE_CONDITIONAL이 그렇게 틀린다). 잡은 뒤 새
 * 문장으로 다시 읽으면 그 제출이 보이므로(READ COMMITTED) "FINISHING에서 결과를 기다린다"로 고친다. 커밋 전이라 그 FINISHED는
 * 아무도 보지 못했고, 종료 소식은 고친 뒤의 상태로만 건다.
 *
 * <p>끝내기를 읽은 상태로만 잡는 까닭. 끝내기로 잡은 행은 이 트랜잭션의 FINISHED라서 잡기 전의 상태를 다시 읽을 수 없다. 잡기의
 * 조건이 {@code status = 읽은 상태}라서 1행이면 잡기 전의 상태가 읽은 상태 그대로였다는 것을 안다. 그래서 확인은 읽은 상태에서
 * 다시 정하고, 고쳐 쓰는 상태는 잡기 전과 같거나 앞선다(IN_PROGRESS → FINISHING → FINISHED). 시계와 상관이 없다. 조건을
 * {@code status IN ('IN_PROGRESS', 'FINISHING')}로 두면, 시계가 늦은 다른 api 서버가 남이 정한 FINISHING을 잡은 뒤 제 시계로
 * "아직 시간이 남았다"며 IN_PROGRESS로 되돌릴 수 있다. 그 서버는 FINISHING에서 거절해야 할 기권까지 받는다.
 *
 * <p>고쳐 쓰는 법. 잡은 끝내기가 확인과 다르면 잠금을 쥔 채 확인한 상태를 UPDATE 하나로 다시 쓴다
 * ({@link BattleRepository#correctClaimedFinish}, 잡을 때 만든 version일 때만 바꾼다). SAVEPOINT로 되돌린 뒤 다시 써도 됐다.
 * InnoDB는 ROLLBACK TO SAVEPOINT로 UPDATE를 되돌려도 그 행의 잠금을 커밋까지 쥔다(MySQL 8.4 매뉴얼, 8.4.13에서 확인). 끝내기
 * 방법의 트랜잭션은 SAVEPOINT를 둘 수 있는 어느 곳보다 먼저 InnoDB를 읽으므로 이 트랜잭션도 그렇다. 고쳐 쓰기를 고른 것은 문장
 * 하나로 끝나서다. SAVEPOINT를 트랜잭션의 첫 문장으로 두고 재면 되돌릴 때 잠금이 풀린 것처럼 보인다. InnoDB가 아직 트랜잭션에
 * 들어오지 않아서 MySQL이 InnoDB의 트랜잭션을 통째로 되돌리기 때문이다(ADR 0001).
 */
@Component
class ConditionalFinisher extends BattleFinisher {

    ConditionalFinisher(BattleRepository repository, BattleNotifier notifier, BattleClock clock,
            BattleProperties properties, FinishStats stats) {
        super(repository, notifier, clock, properties, stats);
    }

    @Override
    String name() {
        return FinishStrategy.CONDITIONAL.name();
    }

    @Override
    Optional<Battle> load(long battleId) {
        return repository.find(battleId);
    }

    /** 1초마다 도는 확인과 힌트를 연 뒤의 확인. 바꿀 것이 없으면 아무것도 쓰지 않고 잠그지도 않는다(BattleFinisher#review). */
    @Override
    void review(Battle battle, Instant now) {
        review(battle, now, false);
    }

    /**
     * 채점 결과의 확인. 바꿀 것이 없어 보여도 {@link BattleRepository#touch}로 대결 행을 잡고, 잡은 뒤 다시 읽어 확인한다. 같은
     * 대결의 다른 결과가 같은 때 반영되고 있으면 둘 중 뒤의 것이 앞의 것의 커밋을 기다렸다가 둘 다 보고 정한다
     * (BattleFinisher#reviewResult의 예).
     */
    @Override
    void reviewResult(Battle battle, Instant now) {
        review(battle, now, true);
    }

    /** @param claimAnyway 바꿀 것이 없어 보여도 행을 잡는지. 채점 결과만 그렇다 */
    private void review(Battle battle, Instant now, boolean claimAnyway) {
        Ruling ruling = rule(battle, now);
        if (ruling.changesNothing() && !claimAnyway) {
            return;
        }
        if (claim(ruling) == 1) {
            confirm(ruling);
            return;
        }
        stats.conditionalZeroRowClaim();
        // 0행: 그사이 다른 트랜잭션이 상태를 바꿨다(예: 먼저 FINISHING으로 바꿨거나 끝냈다). 한 번 다시 읽고 지금 있는 것으로
        // 한다.
        Battle current = repository.find(battle.id()).orElse(null);
        if (current == null || !current.status().isRunning()) {
            return; // 이미 끝났다. 끝난 대결의 성적과 승자는 바꾸지 않는다.
        }
        Ruling again = rule(current, clock.now());
        if (again.changesNothing() && !claimAnyway) {
            return;
        }
        if (claim(again) == 1) {
            confirm(again);
            return;
        }
        // 다시 잡아도 0행이면 그사이 대결이 끝났다. 커밋된 상태는 앞으로만 가고(IN_PROGRESS → FINISHING → FINISHED), 잡기가
        // 0행이라는 것은 읽은 뒤로 상태가 바뀌었다는 뜻이다. 두 번 바뀌었으면 FINISHED이고, 끝난 대결은 다시 보지 않는다.
        stats.conditionalZeroRowClaim();
        log.info("Battle {} was finished by another transaction while being claimed", battle.id());
    }

    /** 판정의 상태 변화를 조건부 UPDATE로 한다. 바꾼 행 수를 돌려준다. 1이면 이 트랜잭션이 대결 행의 잠금을 쥐었다. */
    private int claim(Ruling ruling) {
        long battleId = ruling.battle().id();
        FinishRules.Finish finish = ruling.finish();
        if (finish != null) {
            // 읽은 상태 그대로일 때만 잡는다(위의 "끝내기를 읽은 상태로만 잡는 까닭").
            return repository.finishFrom(battleId, ruling.battle().status(), finish.winnerUserId(), finish.reason(),
                    ruling.now());
        }
        if (ruling.startsFinishing()) {
            return repository.startFinishing(battleId);
        }
        // 상태는 그대로이고 성적만 바뀌거나, 채점 결과라서 바꿀 것이 없어도 잡는다. 성적도 대결 행을 쥐고 적는다
        // (BattleFinisher의 설명).
        return repository.touch(battleId);
    }

    /**
     * 잡은 뒤의 확인. 잠금을 기다리는 사이 커밋된 것까지 보도록 새 문장으로 다시 읽고(READ COMMITTED), 잡은(잠금을 얻은) 뒤의
     * 시각으로 다시 정한다. 비관적 락이 잠근 뒤에 읽고 시각을 보는 것과 같다.
     */
    private void confirm(Ruling claimed) {
        FinishRules.Finish claimedFinish = claimed.finish();
        if (claimedFinish == null) {
            confirmWhileRunning(claimed);
        } else {
            confirmFinish(claimed, claimedFinish);
        }
    }

    /**
     * FINISHING으로 바꿨거나 version만 올리고 잡은 경우. 행은 여전히 진행 중이라 다시 읽은 행으로 그대로 판정하고, 3단계와 같은
     * 순서로 쓴다(성적, 그리고 판정이 끝내기면 끝내기).
     */
    private void confirmWhileRunning(Ruling claimed) {
        long battleId = claimed.battle().id();
        Battle held = repository.find(battleId).orElseThrow();
        Ruling confirmed = rule(held, clock.now());
        if (confirmed.finish() != null || confirmed.startsFinishing()) {
            // 예: 잡을 때는 상대의 결과가 아직 보이지 않아 기다리기로 했는데, 잡고 보니 그 결과도 커밋돼 있어 이제 끝낼 수 있다.
            stats.conditionalCorrection();
            logCorrection(battleId, claimed.describe(), confirmed.describe());
        } else if (claimed.startsFinishing()) {
            logOutOfTime(battleId); // 잡은 FINISHING이 맞다.
        }
        applyHeld(confirmed, true);
    }

    /**
     * 끝내기로 잡은 경우. 행은 이제 이 트랜잭션의 FINISHED라서 잡기 전의 상태를 다시 읽을 수 없다. 그래도 잡기가
     * {@code status = 처음 읽은 상태}를 조건으로 1행을 바꿨으니 잡기 전의 상태는 처음 읽은 상태다. 그래서 처음 읽은 대결(상태는
     * IN_PROGRESS나 FINISHING, 시작·종료 시각은 바뀌지 않는다)에 다시 읽은 참가자와 제출, 지금 시각을 넣어 다시 정한다.
     */
    private void confirmFinish(Ruling claimed, FinishRules.Finish claimedFinish) {
        long battleId = claimed.battle().id();
        Instant now = clock.now();
        Ruling confirmed = rule(claimed.battle(), now);
        if (claimedFinish.equals(confirmed.decision())) {
            record(confirmed);
            announceFinished(battleId, claimedFinish.reason(), claimedFinish.winnerUserId());
            return;
        }
        // 다르다. 커밋 전이라 아무도 이 FINISHED를 보지 못했다. 잠금을 쥔 채 확인한 상태로 고쳐 쓴다.
        stats.conditionalCorrection();
        long claimedVersion = repository.find(battleId).orElseThrow().version();
        FinishRules.Finish finish = confirmed.finish();
        if (finish != null) {
            // 끝내는 것은 맞는데 이유나 승자가 다르다(예: 잡는 사이 시간이 흘러 조기 종료가 아니라 시간 종료다).
            repository.correctClaimedFinish(battleId, claimedVersion, BattleStatus.FINISHED, finish.winnerUserId(),
                    finish.reason(), now);
            record(confirmed);
            logCorrection(battleId, claimed.describe(), confirmed.describe());
            announceFinished(battleId, finish.reason(), finish.winnerUserId());
            return;
        }
        // 아직 끝낼 때가 아니다. 시간이 끝났으면 FINISHING에서 결과를 기다리고(위의 종료 직전 제출), 아니면 진행 중으로 둔다.
        // 잡기 전 상태가 FINISHING이었다면 FinishRules가 시간 종료로 보므로(timeUp) FINISHING으로만 고친다. IN_PROGRESS였다면
        // 그대로 두거나 FINISHING으로 바꾼다. 어느 쪽이든 상태는 잡기 전과 같거나 앞선다. 시계가 늦은 서버도 남이 정한 FINISHING을
        // IN_PROGRESS로 되돌리지 못한다. 남이 FINISHING으로 바꿨다면 이 잡기는 0행이었다.
        boolean timeUp = confirmed.decision() instanceof FinishRules.Continue next && next.timeUp();
        BattleStatus reopened = timeUp ? BattleStatus.FINISHING : BattleStatus.IN_PROGRESS;
        repository.correctClaimedFinish(battleId, claimedVersion, reopened, null, null, null);
        record(confirmed);
        logCorrection(battleId, claimed.describe(), reopened.name());
        if (timeUp) {
            logOutOfTime(battleId);
        }
    }

    @Override
    Instant forfeit(long battleId, long userId) {
        Battle battle = repository.find(battleId).orElseThrow(BattleFinisher::battleNotFound);
        List<Participant> participants = participantsOf(battleId, userId);
        Instant now = clock.now();
        Long winner = forfeitWinner(battle, participants, userId, now);
        if (repository.forfeit(battleId, winner, now) == 1) {
            // 잡았다. 받을 조건(진행 중, 종료 시각 전)은 이 UPDATE가 행의 잠금을 얻은 뒤에 확인했다. 기권은 성적을 다시 매기지
            // 않는다. 지금 적힌 성적이 최신이라서다. 커밋된 채점 결과는 모두 커밋하기 전에 대결 행을 잡고 다시 읽어 확인한 성적을
            // 적었다(reviewResult). 그러니 이 UPDATE가 행을 얻은 때 커밋돼 있던 결과는 모두 성적에 들어 있다. 이 뒤에 커밋하는
            // 결과는 끝난 대결을 보고 성적을 바꾸지 않는다(기권 뒤에 온 결과라는 직렬 순서다).
            announceFinished(battleId, FinishReason.FORFEIT, winner);
            return now;
        }
        stats.conditionalZeroRowClaim();
        // 0행: 그사이 다른 트랜잭션이 끝냈거나 FINISHING으로 바꿨다. 다시 읽고 지금 있는 것으로 답한다. 커밋된 상태는 앞으로만
        // 간다(끝내기를 읽은 상태로만 잡으므로 시계가 다른 서버도 되돌리지 않는다). 그래서 다시 읽은 대결은 기권을 받을 수 없는
        // 상태이고, 아래 줄이 그 이유(BATTLE_OVER)로 거절한다.
        Battle current = repository.find(battleId).orElseThrow(BattleFinisher::battleNotFound);
        forfeitWinner(current, participants, userId, now);
        throw new IllegalStateException("Battle " + battleId + " refused a forfeit but still looks open: " + current);
    }
}
