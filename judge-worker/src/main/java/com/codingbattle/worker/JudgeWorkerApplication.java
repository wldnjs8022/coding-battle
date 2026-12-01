package com.codingbattle.worker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * 채점 워커. 0단계에서는 뜨기만 하고, 2단계에서 RabbitMQ 소비를 붙인다.
 */
@SpringBootApplication
public class JudgeWorkerApplication {

    private static final Logger log = LoggerFactory.getLogger(JudgeWorkerApplication.class);

    public static void main(String[] args) {
        SpringApplication.run(JudgeWorkerApplication.class, args);
    }

    @Bean
    ApplicationRunner announce() {
        return args -> log.info("judge-worker started. Queue consumption arrives in stage 2.");
    }
}
