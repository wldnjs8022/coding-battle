package com.codingbattle.worker;

import com.codingbattle.judge.DockerJudge;
import com.codingbattle.judge.DockerJudgeSettings;
import com.codingbattle.judge.Judge;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class JudgeConfiguration {

    /**
     * Docker 컨테이너에서 채점하는 진짜 채점기. 다른 Judge 빈이 이미 있으면 만들지 않는다. 통합 테스트는 이렇게 해서
     * Docker 없이 가짜 채점기를 쓴다.
     *
     * <p>@ConditionalOnMissingBean은 그때까지 등록된 빈만 보고 판단한다. 테스트가 @Import로 넣은 설정은 애플리케이션의
     * 설정보다 먼저 등록되므로 여기서 보인다.
     */
    @Bean
    @ConditionalOnMissingBean(Judge.class)
    DockerJudge dockerJudge(JudgeProperties judgeProperties) {
        return new DockerJudge(new DockerJudgeSettings(judgeProperties.dockerCommand(), judgeProperties.image()));
    }
}
