package com.codingbattle.judge;

/**
 * {@link DockerJudge} 설정.
 *
 * @param dockerCommand docker 실행 파일. PATH에 있으면 "docker", 아니면 절대 경로(예: /usr/local/bin/docker)
 * @param image         채점용 이미지. ./gradlew :judge-core:buildJudgeImage 가 만든다
 */
public record DockerJudgeSettings(String dockerCommand, String image) {

    public static final String DEFAULT_IMAGE = "coding-battle/judge-java:1";

    public DockerJudgeSettings {
        if (dockerCommand == null || dockerCommand.isBlank()) {
            throw new IllegalArgumentException("dockerCommand must not be blank");
        }
        if (image == null || image.isBlank()) {
            throw new IllegalArgumentException("image must not be blank");
        }
    }

    public static DockerJudgeSettings defaults() {
        return new DockerJudgeSettings("docker", DEFAULT_IMAGE);
    }
}
