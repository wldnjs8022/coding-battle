package com.codingbattle.worker;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * 채점 워커. judge.request 큐에서 채점 요청을 하나씩 받아 Docker 컨테이너로 채점하고, 결과를 judge.result 큐로 보낸다.
 * 요청을 받는 곳은 {@link JudgeRequestListener}다.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class JudgeWorkerApplication {

    public static void main(String[] args) {
        SpringApplication.run(JudgeWorkerApplication.class, args);
    }
}
