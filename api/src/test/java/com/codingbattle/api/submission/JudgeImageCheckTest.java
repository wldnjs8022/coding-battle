package com.codingbattle.api.submission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.codingbattle.api.FakeJudge;
import com.codingbattle.judge.DockerJudge;
import com.codingbattle.judge.DockerJudgeSettings;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * 채점 이미지가 없을 때 서버를 멈추지 않고 경고만 남기는지 본다. Spring 없이, isImageAvailable()의 결과만 바꾼
 * DockerJudge를 넣고 로그 출력을 확인한다.
 */
@ExtendWith(OutputCaptureExtension.class)
class JudgeImageCheckTest {

    private static final String BUILD_COMMAND = "./gradlew :judge-core:buildJudgeImage";

    @Test
    void warnsWithEveryLikelyCauseWhenTheImageIsNotAvailable(CapturedOutput output) {
        new JudgeImageCheck(dockerJudge(() -> false)).warnIfImageMissing();

        // isImageAvailable()은 Docker가 꺼져 있거나 docker 명령을 못 찾아도 false라서, 이미지를 만들라는 말만 하면 헛걸음이다.
        assertThat(output.getAll())
                .contains("WARN", DockerJudgeSettings.DEFAULT_IMAGE, BUILD_COMMAND)
                .contains("Docker is running", "docker command 'docker'");
    }

    @Test
    void warnsInsteadOfFailingWhenTheCheckItselfFails(CapturedOutput output) {
        JudgeImageCheck check = new JudgeImageCheck(dockerJudge(() -> {
            throw new IllegalStateException("Cannot connect to the Docker daemon");
        }));

        assertThatCode(check::warnIfImageMissing).doesNotThrowAnyException();
        assertThat(output.getAll()).contains("WARN", "Cannot connect to the Docker daemon", BUILD_COMMAND);
    }

    @Test
    void staysQuietWhenTheImageIsAvailable(CapturedOutput output) {
        new JudgeImageCheck(dockerJudge(() -> true)).warnIfImageMissing();

        assertThat(output.getAll()).doesNotContain(BUILD_COMMAND);
    }

    @Test
    void skipsJudgesThatDoNotUseDocker(CapturedOutput output) {
        new JudgeImageCheck(request -> FakeJudge.ACCEPTED).warnIfImageMissing();

        assertThat(output.getAll()).doesNotContain(BUILD_COMMAND);
    }

    /** isImageAvailable()만 바꾼 DockerJudge. 진짜 Docker는 부르지 않는다. */
    private static DockerJudge dockerJudge(BooleanSupplier imageAvailable) {
        return new DockerJudge(DockerJudgeSettings.defaults()) {
            @Override
            public boolean isImageAvailable() {
                return imageAvailable.getAsBoolean();
            }
        };
    }
}
