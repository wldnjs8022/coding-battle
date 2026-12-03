package com.codingbattle.api.battle;

import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * 끝내기 방법들이 겪은 일을 센다. 4단계의 동시성 실험이 방법을 견줄 때 읽는다({@link #snapshot}, {@link #reset}). 메모리에만 있고
 * api를 다시 켜면 0부터 센다. 세는 것은 일이 일어난 때이고, 그 트랜잭션이 나중에 롤백돼도 빼지 않는다.
 *
 * <ul>
 *   <li>낙관적 락({@link OptimisticFinisher}): 충돌(버전을 비교한 UPDATE가 0행), 다시 시도, 그만둠(시도 횟수를 다 씀).</li>
 *   <li>조건부 UPDATE({@link ConditionalFinisher}): 0행인 잡기(그사이 다른 쪽이 상태를 바꿨다), 확인하고 고침(잡은 뒤 다시
 *       읽고 정한 것이 잡을 때 정한 것과 달라 행을 고쳤다).</li>
 * </ul>
 */
@Component
public class FinishStats {

    private final AtomicLong optimisticConflicts = new AtomicLong();
    private final AtomicLong optimisticRetries = new AtomicLong();
    private final AtomicLong optimisticGiveUps = new AtomicLong();
    private final AtomicLong conditionalZeroRowClaims = new AtomicLong();
    private final AtomicLong conditionalCorrections = new AtomicLong();

    void optimisticConflict() {
        optimisticConflicts.incrementAndGet();
    }

    void optimisticRetry() {
        optimisticRetries.incrementAndGet();
    }

    void optimisticGiveUp() {
        optimisticGiveUps.incrementAndGet();
    }

    void conditionalZeroRowClaim() {
        conditionalZeroRowClaims.incrementAndGet();
    }

    void conditionalCorrection() {
        conditionalCorrections.incrementAndGet();
    }

    /** 지금까지 센 값. */
    public Snapshot snapshot() {
        return new Snapshot(optimisticConflicts.get(), optimisticRetries.get(), optimisticGiveUps.get(),
                conditionalZeroRowClaims.get(), conditionalCorrections.get());
    }

    /** 모두 0으로 되돌린다. 실험이 한 칸(방법 × 상황)을 시작하기 전에 부른다. */
    public void reset() {
        optimisticConflicts.set(0);
        optimisticRetries.set(0);
        optimisticGiveUps.set(0);
        conditionalZeroRowClaims.set(0);
        conditionalCorrections.set(0);
    }

    /**
     * 센 값 한 묶음.
     *
     * @param optimisticConflicts      낙관적 락의 쓰기가 0행이었던 횟수(그사이 대결이 바뀌었다)
     * @param optimisticRetries        충돌 뒤 다시 읽고 다시 정한 횟수
     * @param optimisticGiveUps        시도 횟수를 다 써서 그만둔 횟수. 확인이면 다음 확인에 맡겼고, 기권이면 409(BATTLE_BUSY)로 답했다
     * @param conditionalZeroRowClaims 조건부 UPDATE로 잡으려 했는데 0행이었던 횟수
     * @param conditionalCorrections   잡은 뒤 다시 읽어 확인한 결과가 달라 같은 트랜잭션에서 행을 고친 횟수
     */
    public record Snapshot(
            long optimisticConflicts,
            long optimisticRetries,
            long optimisticGiveUps,
            long conditionalZeroRowClaims,
            long conditionalCorrections) {

        /** 이 묶음에서 earlier를 뺀 값. 실험 한 칸 동안 늘어난 만큼을 볼 때 쓴다. */
        public Snapshot minus(Snapshot earlier) {
            return new Snapshot(
                    optimisticConflicts - earlier.optimisticConflicts,
                    optimisticRetries - earlier.optimisticRetries,
                    optimisticGiveUps - earlier.optimisticGiveUps,
                    conditionalZeroRowClaims - earlier.conditionalZeroRowClaims,
                    conditionalCorrections - earlier.conditionalCorrections);
        }
    }
}
