package com.codingbattle.worker;

import com.codingbattle.judge.DockerJudgeSettings;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 채점 설정 (application.yml의 app.judge). 동시에 채점하는 수는 여기가 아니라 spring.rabbitmq.listener.simple.concurrency다.
 *
 * @param dockerCommand   docker 실행 파일. PATH에서 못 찾으면 절대 경로(예: /usr/local/bin/docker)
 * @param image           채점용 Docker 이미지. ./gradlew :judge-core:buildJudgeImage 가 만든다
 * @param shutdownTimeout 워커를 끌 때 채점 중인 요청이 끝나기를 기다려 주는 최대 시간. 넘으면 채널을 닫고 끈다
 */
@ConfigurationProperties("app.judge")
public record JudgeProperties(
        @DefaultValue("docker") String dockerCommand,
        @DefaultValue(DockerJudgeSettings.DEFAULT_IMAGE) String image,
        @DefaultValue("30s") Duration shutdownTimeout) {
}
