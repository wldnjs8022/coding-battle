package com.codingbattle.api.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 대결 코드가 "지금"을 읽는 시계(battle.BattleClock). 실제로는 시스템 시계(UTC)이고, 통합 테스트는 손으로 돌리는 시계를
 * {@code @Primary} 빈으로 더 넣어 이것 대신 쓰게 한다.
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
