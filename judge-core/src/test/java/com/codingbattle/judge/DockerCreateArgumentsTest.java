package com.codingbattle.judge;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 컨테이너를 만들 때 거는 제한이 빠지지 않았는지 본다. 각 옵션의 이유는 judge-images/java/README.md에 있다. */
class DockerCreateArgumentsTest {

    private final DockerJudge judge = new DockerJudge(DockerJudgeSettings.defaults());
    private final SandboxLimits limits = new SandboxLimits(2000, 10_000, 192, 397, 78, List.of(1 << 20), 74_000);

    @Test
    void containerIsLockedDown() {
        List<String> arguments = judge.createArguments("judge-test", limits);

        assertThat(arguments.getFirst()).isEqualTo("create");
        assertThat(arguments.getLast()).isEqualTo(DockerJudgeSettings.DEFAULT_IMAGE);
        assertThat(arguments).contains("--interactive", "--rm", "--init", "--read-only");
        assertThat(String.join(" ", arguments))
                .contains("--name judge-test")
                .contains("--pull never")
                .contains("--network none")
                .contains("--ipc none")
                .contains("--sysctl fs.mqueue.queues_max=0")
                .contains("--sysctl kernel.shmmni=0")
                .contains("--sysctl kernel.msgmni=0")
                .contains("--sysctl kernel.sem=0 0 0 0")
                .contains("--tmpfs /tmp:rw,nosuid,nodev,noexec,size=78m,mode=755")
                .contains("--memory 397m --memory-swap 397m")
                .contains("--cpus 1")
                .contains("--pids-limit 64")
                .contains("--security-opt no-new-privileges")
                .contains("--log-driver none");
    }

    @Test
    void runnerIsRootWithOnlyTheThreePrivilegesItNeeds() {
        // runner는 root지만 특권은 제출 코드를 nobody로 바꿔 띄우는 데(SETUID, SETGID)와
        // 그 프로세스를 끝내는 데(KILL) 필요한 셋뿐이다.
        String arguments = String.join(" ", judge.createArguments("judge-test", limits));

        assertThat(arguments)
                .contains("--user 0:0")
                .contains("--cap-drop ALL --cap-add SETUID --cap-add SETGID --cap-add KILL");
    }

    @Test
    void containerNamesStartWithJudgeAndAreUnique() {
        String first = judge.newContainerName();
        String second = judge.newContainerName();

        assertThat(first).startsWith("judge-").isNotEqualTo(second);
    }
}
