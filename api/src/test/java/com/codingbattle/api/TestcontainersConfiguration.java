package com.codingbattle.api;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 테스트용 MySQL과 RabbitMQ. {@code @ServiceConnection}이 컨테이너의 주소와 계정을 spring.datasource, spring.rabbitmq
 * 설정 대신 넣어 준다. 컨테이너는 Spring 컨텍스트와 함께 뜨고 함께 내려간다. docker compose로 띄운 것과는 따로라서
 * 테스트가 로컬 DB와 큐를 건드리지 않는다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    MySQLContainer mysqlContainer() {
        return new MySQLContainer(DockerImageName.parse("mysql:8.4"));
    }

    /** docker-compose.yml과 같은 이미지. 큐 동작(quorum queue의 배달 한도 등)이 RabbitMQ 버전마다 다를 수 있다. */
    @Bean
    @ServiceConnection
    RabbitMQContainer rabbitMqContainer() {
        return new RabbitMQContainer(DockerImageName.parse("rabbitmq:4-management"));
    }
}
