package com.codingbattle.worker;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 테스트용 RabbitMQ. docker-compose.yml과 같은 이미지를 쓴다. {@code @ServiceConnection}이 컨테이너의 주소와 계정을
 * spring.rabbitmq 설정 대신 넣어 준다. 컨테이너는 Spring 컨텍스트와 함께 뜨고 함께 내려간다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    RabbitMQContainer rabbitContainer() {
        // quorum queue는 큐의 메시지 수(ready, unacked)를 tick마다 모아서 알려 준다. 기본값 5초면 rabbitmqctl list_queues의
        // 숫자가 5초까지 늦어서, "채점하는 동안 요청이 unacked로 남아 있다"를 보려면 그만큼 기다려야 한다. 테스트에서는 0.2초로 줄인다.
        return new RabbitMQContainer(DockerImageName.parse("rabbitmq:4-management"))
                .withEnv("RABBITMQ_SERVER_ADDITIONAL_ERL_ARGS", "-rabbit quorum_tick_interval 200");
    }
}
