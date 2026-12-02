package com.codingbattle.api;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import tools.jackson.databind.json.JsonMapper;

/**
 * 통합 테스트에서 대결을 다루는 장치들. 손으로 돌리는 시계({@link TestClock}), 서버가 보낸 대결 소식의 기록
 * ({@link BattleMessages}), 채점 결과 트랜잭션의 격리 수준 기록({@link TransactionIsolationProbe}).
 */
@TestConfiguration(proxyBeanMethods = false)
public class BattleTestConfiguration {

    /** 대결 코드가 시스템 시계(config.ClockConfig) 대신 이 시계를 쓰게 한다. */
    @Bean
    @Primary
    TestClock testClock() {
        return new TestClock();
    }

    @Bean
    BattleMessages battleMessages(JsonMapper jsonMapper) {
        return new BattleMessages(jsonMapper);
    }

    /** 브로커 채널에 기록기를 붙인다. WebSocket 설정(config.WebSocketConfig)에 더해 이 설정도 적용된다. */
    @Bean
    WebSocketMessageBrokerConfigurer recordBattleMessages(BattleMessages battleMessages) {
        return new WebSocketMessageBrokerConfigurer() {
            @Override
            public void configureMessageBroker(MessageBrokerRegistry registry) {
                registry.configureBrokerChannel().interceptors(battleMessages);
            }
        };
    }

    @Bean
    TransactionIsolationProbe transactionIsolationProbe(JdbcTemplate jdbcTemplate) {
        return new TransactionIsolationProbe(jdbcTemplate);
    }
}
