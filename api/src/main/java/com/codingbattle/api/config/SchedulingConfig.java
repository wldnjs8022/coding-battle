package com.codingbattle.api.config;

import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.TaskSchedulerRouter;

/**
 * {@code @Scheduled} 작업(아웃박스 릴레이, 대결 확인)을 돌리는 스케줄러.
 *
 * <p>원래는 Spring Boot가 이 빈(taskScheduler)을 spring.task.scheduling.* 설정대로 알아서 만든다. 그런데 Boot는
 * TaskScheduler 빈이 하나라도 있으면 만들지 않는다. WebSocket 설정(@EnableWebSocketMessageBroker)이 하트비트용
 * TaskScheduler(messageBrokerTaskScheduler)를 만들기 때문에, 그대로 두면 Boot의 스케줄러가 생기지 않는다. 그러면
 * {@code @Scheduled}는 하나뿐인 TaskScheduler인 브로커의 스케줄러에서 돌고, spring.task.scheduling.pool.size(application.yml의
 * 2)는 아무 데도 쓰이지 않는다. (Spring Boot 4.1.3과 Spring Framework 7.0.11의 코드에서 확인했다: Boot의
 * TaskSchedulingConfigurations, Spring의 TaskSchedulerRouter.)
 *
 * <p>그래서 Boot가 쓰는 빌더(spring.task.scheduling.*을 읽는다)로 이름이 taskScheduler인 빈을 직접 만든다. TaskScheduler
 * 빈이 여럿이면 {@code @Scheduled}는 이 이름의 빈을 고른다.
 *
 * <p>함정이 하나 더 있다. 이 빈은 AsyncTaskExecutor이기도 하다. Boot의 WebSocket 설정은 AsyncTaskExecutor 빈이 하나뿐이면
 * 그것을 STOMP 채널(브라우저에서 오는 프레임, 브라우저로 가는 프레임)의 스레드로 쓰므로, 그대로 두면 모든 연결의 프레임도
 * 이 두 스레드에서 돈다. 그래서 WebSocketConfig가 두 채널에 따로 스레드 풀을 주고, 이 두 스레드는 {@code @Scheduled}
 * 작업(아웃박스 릴레이, 대결 확인)에 남겨 둔다(SchedulingConfigTest가 둘 다 확인한다).
 */
@Configuration(proxyBeanMethods = false)
public class SchedulingConfig {

    @Bean(name = TaskSchedulerRouter.DEFAULT_TASK_SCHEDULER_BEAN_NAME)
    ThreadPoolTaskScheduler taskScheduler(ThreadPoolTaskSchedulerBuilder builder) {
        return builder.build();
    }
}
