package com.codingbattle.api.submission;

import com.codingbattle.judge.DockerJudgeSettings;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 채점 설정 (application.yml의 app.judge).
 *
 * @param dockerCommand docker 실행 파일. PATH에서 못 찾으면 절대 경로(예: /usr/local/bin/docker)
 * @param image         채점용 Docker 이미지. ./gradlew :judge-core:buildJudgeImage 가 만든다
 * @param concurrency   동시에 채점하는 제출 수(채점 스레드 수)
 * @param queueCapacity 채점 스레드가 모두 바쁠 때 기다릴 수 있는 제출 수. 넘치면 그 제출은 SYSTEM_ERROR로 끝난다
 */
@Validated
@ConfigurationProperties("app.judge")
public record JudgeProperties(
        @DefaultValue("docker") @NotBlank String dockerCommand,
        @DefaultValue(DockerJudgeSettings.DEFAULT_IMAGE) @NotBlank String image,
        @DefaultValue("2") @Positive int concurrency,
        @DefaultValue("20") @Positive int queueCapacity) {
}
