package com.codingbattle.api.submission;

import com.codingbattle.judge.DockerJudge;
import com.codingbattle.judge.DockerJudgeSettings;
import com.codingbattle.judge.Judge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 서버가 뜬 뒤 채점 이미지를 쓸 수 있는지 한 번 확인하고, 못 쓰면 경고만 남긴다. 그래도 서버는 뜬다(채점만 SYSTEM_ERROR로 끝난다).
 * 시작 로그의 맨 끝에 찍혀야 눈에 띄므로 ApplicationReadyEvent에서 확인한다.
 */
@Component
public class JudgeImageCheck {

    private static final Logger log = LoggerFactory.getLogger(JudgeImageCheck.class);

    private final Judge judge;

    public JudgeImageCheck(Judge judge) {
        this.judge = judge;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void warnIfImageMissing() {
        // 테스트의 가짜 채점기처럼 Docker를 쓰지 않는 채점기면 확인할 것이 없다.
        if (!(judge instanceof DockerJudge dockerJudge)) {
            return;
        }
        DockerJudgeSettings settings = dockerJudge.settings();
        try {
            // isImageAvailable()은 이미지가 없을 때뿐 아니라 docker 명령을 못 찾거나 Docker가 꺼져 있을 때도 false다.
            // 그래서 경고에 세 가지 원인을 모두 적는다.
            if (!dockerJudge.isImageAvailable()) {
                log.warn("Judge image {} is not available. Check that Docker is running, that the docker command '{}' "
                                + "can be found (app.judge.docker-command), and that the image was built with "
                                + "./gradlew :judge-core:buildJudgeImage. Until then every submission ends as SYSTEM_ERROR.",
                        settings.image(), settings.dockerCommand());
            }
        } catch (RuntimeException e) {
            // 확인하다 실패해도 서버 시작을 막지 않는다.
            log.warn("Could not check judge image {} ({}). Make sure Docker is running and run "
                    + "./gradlew :judge-core:buildJudgeImage; until then every submission ends as SYSTEM_ERROR.",
                    settings.image(), e.toString());
        }
    }
}
