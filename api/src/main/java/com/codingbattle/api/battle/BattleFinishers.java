package com.codingbattle.api.battle;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

/**
 * 지금 쓰는 끝내기 방법. 처음에는 application.yml의 app.battle.finish-strategy가 고른 방법이다.
 *
 * <p>테스트와 동시성 실험은 Spring 컨텍스트(와 Testcontainers의 MySQL, RabbitMQ)를 한 번만 띄우고 그 안에서 방법을 바꿔 가며
 * 견준다({@link #use}). 바꾼 뒤에 시작하는 확인부터 새 방법을 쓰고, 이미 돌고 있는 확인은 시작할 때 고른 방법으로 마친다.
 * 그래서 바꾸는 순간에는 두 방법이 같은 대결을 함께 만질 수 있다. 세 방법이 모두 3단계의 조건부 UPDATE와 버전 규칙을 지키므로
 * 섞여도 두 번 끝내거나 낡은 판정으로 덮어쓰지 않는다. application.yml로는 세 방법만 고를 수 있고, 테스트에만 있는 순진한
 * 방법은 {@link #use(BattleFinisher)}로만 넣는다.
 */
@Component
public class BattleFinishers {

    private final Map<FinishStrategy, BattleFinisher> finishers = new EnumMap<>(FinishStrategy.class);
    private final FinishStrategy configured;
    private final AtomicReference<BattleFinisher> current;

    BattleFinishers(PessimisticFinisher pessimistic, ConditionalFinisher conditional, OptimisticFinisher optimistic,
            BattleProperties properties) {
        finishers.put(FinishStrategy.PESSIMISTIC, pessimistic);
        finishers.put(FinishStrategy.CONDITIONAL, conditional);
        finishers.put(FinishStrategy.OPTIMISTIC, optimistic);
        this.configured = properties.finishStrategy();
        this.current = new AtomicReference<>(finishers.get(configured));
    }

    /** 지금 쓰는 방법. 확인 한 번(트랜잭션 하나) 동안은 처음 받은 것을 계속 쓴다. */
    BattleFinisher current() {
        return current.get();
    }

    /** application.yml이 고른 방법. */
    public FinishStrategy configured() {
        return configured;
    }

    BattleFinisher of(FinishStrategy strategy) {
        return finishers.get(strategy);
    }

    /** 테스트와 실험용: 세 방법 중 하나로 바꾼다. */
    void use(FinishStrategy strategy) {
        current.set(of(strategy));
    }

    /** 테스트와 실험용: 테스트에만 있는 방법(순진한 조건부 UPDATE 등)이나 설정을 바꾼 방법으로 바꾼다. */
    void use(BattleFinisher finisher) {
        current.set(finisher);
    }

    /** 테스트와 실험용: application.yml이 고른 방법으로 되돌린다. */
    void useConfigured() {
        use(configured);
    }
}
