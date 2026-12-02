package com.codingbattle.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

// @EnableScheduling은 아웃박스 릴레이(outbox.OutboxRelay)와 대결 확인(battle.BattleTicker)의 @Scheduled를 돌린다.
// 두 작업이 함께 쓰는 스케줄러는 config.SchedulingConfig에 있다.
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class ApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(ApiApplication.class, args);
    }
}
