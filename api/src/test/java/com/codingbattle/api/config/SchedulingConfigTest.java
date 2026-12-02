package com.codingbattle.api.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.api.IntegrationTest;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.TaskSchedulerRouter;

/**
 * {@code @Scheduled} 작업(아웃박스 릴레이, 대결 확인)이 spring.task.scheduling.pool.size(2)대로 만든 스케줄러에서 도는지 본다.
 * WebSocket 설정이 만드는 브로커용 스케줄러가 있어도 Spring Boot의 기본 스케줄러를 잃지 않았는지(SchedulingConfig), 그리고 그
 * 스케줄러의 스레드를 STOMP 채널이 가져다 쓰지 않는지(WebSocketConfig) 확인한다.
 */
@IntegrationTest
class SchedulingConfigTest {

    @Autowired
    ConfigurableApplicationContext context;

    @Test
    void scheduledTasksRunOnTheTwoThreadSchedulerNotOnTheBrokers() throws Exception {
        assertThat(context.getBeansOfType(TaskScheduler.class)).containsKeys("taskScheduler", "messageBrokerTaskScheduler");
        ThreadPoolTaskScheduler taskScheduler = context.getBean("taskScheduler", ThreadPoolTaskScheduler.class);
        assertThat(taskScheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(2);

        // @Scheduled는 이 라우터로 스케줄러를 고른다(ScheduledAnnotationBeanPostProcessor). 같은 방법으로 작업 하나를 맡겨
        // 어느 스레드에서 도는지 본다. Boot의 스케줄러 스레드는 이름이 scheduling-으로, 브로커의 것은 MessageBroker-로 시작한다.
        TaskSchedulerRouter router = new TaskSchedulerRouter();
        router.setBeanFactory(context.getBeanFactory());
        try {
            CompletableFuture<String> thread = new CompletableFuture<>();
            router.schedule(() -> thread.complete(Thread.currentThread().getName()), Instant.now());
            assertThat(thread.get(10, TimeUnit.SECONDS)).startsWith("scheduling-");
        } finally {
            router.destroy();
        }
    }

    /**
     * STOMP의 두 채널(브라우저에서 오는 프레임, 브라우저로 가는 프레임)은 자기 스레드 풀에서 돈다. Spring Boot는 AsyncTaskExecutor
     * 빈이 하나뿐이면 그것을 두 채널에 쓰는데, 이 앱에서는 그것이 위의 taskScheduler라서 그대로 두면 모든 연결의 프레임이 대결
     * 확인, 아웃박스 릴레이와 스레드 둘을 나눠 쓴다.
     */
    @Test
    void stompChannelsHaveTheirOwnThreadsNotTheSchedulers() {
        Object taskScheduler = context.getBean("taskScheduler");
        Map<String, String> threadPrefixes = Map.of(
                "clientInboundChannel", "clientInboundChannel-",
                "clientOutboundChannel", "clientOutboundChannel-");
        threadPrefixes.forEach((channelName, threadPrefix) -> {
            ExecutorSubscribableChannel channel = context.getBean(channelName, ExecutorSubscribableChannel.class);
            assertThat(channel.getExecutor()).as(channelName)
                    .isNotSameAs(taskScheduler)
                    .isSameAs(context.getBean(channelName + "Executor"))
                    .isInstanceOfSatisfying(ThreadPoolTaskExecutor.class, executor ->
                            assertThat(executor.getThreadNamePrefix()).isEqualTo(threadPrefix));
        });
    }
}
