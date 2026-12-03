package com.codingbattle.api.battle;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 비관적 락(3단계의 방법, 기본값). "잠그고, 정한다." 대결 행을 먼저 잠그고(SELECT ... FOR UPDATE) 참가자와 제출을 읽고 정하고
 * 쓴다({@link BattleRepository}의 약속).
 *
 * <p>같은 대결을 끝내려는 쪽(채점 결과, 스케줄러, 힌트, 기권)과 제출은 모두 이 잠금 앞에 줄을 선다. 잠금을 얻은 뒤에 읽으므로
 * 앞 사람이 커밋한 것을 모두 보고(READ COMMITTED), 앞 사람이 끝냈으면 끝난 것을 본다. 종료 직전에 들어온 제출도 그 제출이
 * 커밋된 뒤에야 잠금을 얻으므로 놓치지 않는다. 그래서 판정이 늘 최신이고, 확인하고 고치는 단계가 없다. 같은 대결의 채점 결과
 * 둘이 같은 때 와도 뒤의 것이 앞의 것의 커밋을 기다렸다가 둘 다 보고 정하므로, 채점 결과의 확인({@link #reviewResult})도 따로
 * 할 것이 없다.
 *
 * <p>대가: 할 일이 없는 확인(1초마다 도는 확인의 대부분)도 잠근다. 줄을 선 트랜잭션은 기다리는 동안 DB 연결을 하나씩 쥐고
 * 있어서, 한 대결에 요청이 몰리면 연결 풀(HikariCP 기본 10개)이 줄 선 트랜잭션으로 차고 다른 대결의 요청까지 연결을 기다린다.
 */
@Component
class PessimisticFinisher extends BattleFinisher {

    PessimisticFinisher(BattleRepository repository, BattleNotifier notifier, BattleClock clock,
            BattleProperties properties, FinishStats stats) {
        super(repository, notifier, clock, properties, stats);
    }

    @Override
    String name() {
        return FinishStrategy.PESSIMISTIC.name();
    }

    @Override
    Optional<Battle> load(long battleId) {
        return repository.lock(battleId);
    }

    /** battle은 잠근 뒤에 읽은 값이다. 잠금을 쥐고 있으니 판정대로 바로 쓴다. */
    @Override
    void review(Battle battle, Instant now) {
        applyHeld(rule(battle, now), false);
    }

    @Override
    Instant forfeit(long battleId, long userId) {
        Battle battle = repository.lock(battleId).orElseThrow(BattleFinisher::battleNotFound);
        List<Participant> participants = participantsOf(battleId, userId);
        // 시각은 잠금을 얻은 뒤에 읽는다(제출과 같다). 종료 직전의 기권과 시간 종료 확인이 겹쳐도 먼저 잠근 쪽의 시각으로 정한다.
        Instant now = clock.now();
        finishHeld(battleId, FinishReason.FORFEIT, forfeitWinner(battle, participants, userId, now), now);
        return now;
    }
}
