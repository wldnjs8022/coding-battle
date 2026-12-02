package com.codingbattle.api;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 테스트가 손으로 돌리는 시계. 대결 코드(battle.BattleClock)는 이 시계로 "지금"을 읽는다. 저절로 흐르지 않고
 * {@link #advance}로만 앞으로 간다. 그래서 30분을 기다리지 않고 시간 종료를 확인하고, "시작하고 10초 뒤에 맞혔다"를
 * 정확히 만든다.
 *
 * <p>모든 통합 테스트가 이 시계 하나를 같이 쓴다({@link BattleTestConfiguration}). 뒤로 돌리지는 않는다. 앞 테스트의
 * 대결은 시계가 앞으로 가면 시간이 끝나 스케줄러가 정리할 뿐이고, 테스트마다 지금 시각에서 새 대결을 만든다.
 */
public class TestClock extends Clock {

    private final AtomicReference<Instant> now;

    /** 시작은 실제 지금(초 아래는 버림)이다. */
    public TestClock() {
        this.now = new AtomicReference<>(Instant.now().truncatedTo(ChronoUnit.SECONDS));
    }

    @Override
    public Instant instant() {
        return now.get();
    }

    /** 시계를 duration만큼 앞으로 돌리고, 돌린 뒤의 시각을 돌려준다. */
    public Instant advance(Duration duration) {
        if (duration.isNegative()) {
            throw new IllegalArgumentException("The test clock only moves forward: " + duration);
        }
        return now.updateAndGet(instant -> instant.plus(duration));
    }

    /** target이 지금보다 뒤면 그때까지 돌린다. 이미 지났으면 그대로 둔다. */
    public Instant advanceTo(Instant target) {
        return now.updateAndGet(instant -> instant.isBefore(target) ? target : instant);
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        throw new UnsupportedOperationException("The battle code only reads instants");
    }
}
