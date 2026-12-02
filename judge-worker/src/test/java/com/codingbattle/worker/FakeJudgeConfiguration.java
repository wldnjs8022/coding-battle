package com.codingbattle.worker;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * 통합 테스트용 채점기. 이 빈이 있으면 애플리케이션의 JudgeConfiguration이 진짜 채점기(DockerJudge)를 만들지 않는다.
 * 그래서 통합 테스트는 Docker 채점 이미지 없이, 빠르고 늘 같은 결과로 돈다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class FakeJudgeConfiguration {

    @Bean
    FakeJudge fakeJudge() {
        return new FakeJudge();
    }
}
