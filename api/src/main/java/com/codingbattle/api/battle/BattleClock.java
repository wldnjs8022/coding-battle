package com.codingbattle.api.battle;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;

/**
 * 대결 코드가 쓰는 "지금". 시작·종료 시각, 제출 시각, 힌트를 연 시각, 스케줄러의 시간 확인이 모두 이것을 쓴다.
 *
 * <p>시계를 Clock 빈({@code config.ClockConfig})으로 받아 두는 이유는 테스트다. 테스트는 이 빈을 손으로 돌리는 시계로
 * 바꿔서, 30분을 기다리지 않고 시간 종료를 확인하고 "몇 초에 맞혔다"를 정확히 맞춘다.
 *
 * <p>밀리초 아래는 버린다. 브라우저의 Date는 밀리초까지만 다루고, 이렇게 해 두면 DB(DATETIME(6))에 넣었다 다시 읽어도 값이
 * 그대로라서 소식(STOMP)에 실은 시각과 GET으로 읽은 시각이 글자까지 같다.
 */
@Component
class BattleClock {

    private final Clock clock;

    BattleClock(Clock clock) {
        this.clock = clock;
    }

    Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
