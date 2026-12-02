package com.codingbattle.judge;

import com.codingbattle.common.judge.Verdict;
import com.codingbattle.common.problem.ProblemDefinition;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 제출마다 Docker 컨테이너를 하나 띄워 채점한다.
 *
 * <ol>
 *   <li>{@code docker create}로 제한을 건 컨테이너를 만든다. 이미지는 judge-images/java이고 안에서 runner가 돈다.</li>
 *   <li>{@code docker start -a -i}로 시작한다. runner가 인사하면 버전을 확인하고, stdin으로 소스 코드와 테스트 입력을
 *       보낸다. 기대 출력은 보내지 않는다.</li>
 *   <li>runner가 컴파일하고 테스트를 하나씩 돌려 stdout으로 결과를 보내면, 여기서 기대 출력과 비교해 판정한다.</li>
 *   <li>처음 실패한 테스트에서 판정을 끝내고 컨테이너를 없앤다. 채점이 어떻게 끝나든 돌아가기 전에 컨테이너를 지운다
 *       (신호에 끊긴 docker create만은 지우지 못한 채 남을 수 있다. judge() 안의 주석 참고).</li>
 * </ol>
 *
 * <p>{@code docker run} 한 번 대신 create와 start로 나눈 이유: docker run은 만들기와 시작하기를 한 번에 해서, 도중에
 * 멈추면 컨테이너가 벌써 만들어졌는지 알 수 없다. 그때 보낸 docker rm은 아무것도 지우지 못하고, 그 뒤에 컨테이너가
 * 만들어져 혼자 돌 수 있다. create가 성공했다면 컨테이너는 그 이름으로 반드시 있으니 언제든 docker rm -f로 지울 수 있다.
 *
 * <p>호출마다 컨테이너와 스레드를 따로 쓰고 공유하는 상태가 없어서, 여러 스레드에서 동시에 불러도 된다.
 * 프로토콜은 {@link RunnerProtocol}, 제한 값은 {@link SandboxLimits}, 옵션마다 이유는 judge-images/java/README.md에 있다.
 */
public class DockerJudge implements Judge {

    private static final Logger log = LoggerFactory.getLogger(DockerJudge.class);

    private final DockerJudgeSettings settings;
    private final DockerCli dockerCli;

    public DockerJudge(DockerJudgeSettings settings) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.dockerCli = new DockerCli(settings.dockerCommand());
    }

    @Override
    public JudgeResult judge(JudgeRequest request) {
        if (request.sourceCode().getBytes(StandardCharsets.UTF_8).length > RunnerProtocol.MAX_SOURCE_BYTES) {
            return new JudgeResult(Verdict.CE, null, null, JudgeMessages.SOURCE_TOO_LONG);
        }
        SandboxLimits limits;
        try {
            limits = limitsFor(request.problem());
        } catch (IOException e) {
            log.error("cannot read test files of {}", request.problem().slug(), e);
            return systemError("테스트케이스 파일을 읽을 수 없어요: " + e.getMessage());
        }

        String containerName = newContainerName();
        DockerCli.Result created = dockerCli.run(createArguments(containerName, limits));
        if (!created.succeeded()) {
            dockerCli.forceRemove(containerName); // 시간 초과나 신호로 결과를 못 봤다면 만들어졌을 수도 있다
            if (JudgeSession.STOPPED_BY_SIGNAL.contains(created.exitCode())) {
                // 서버를 끄는 신호가 docker create에도 갔다(JudgeSession.STOPPED_BY_SIGNAL). Docker나 이미지의 문제가 아니니
                // 원인을 찾지 않고, 다시 채점하면 되는 결과로 돌려준다. 끊긴 create는 데몬이 위의 rm 뒤에 마저 끝낼 수도 있어서,
                // 드물게 시작하지 않은 컨테이너(Created)가 남을 수 있다.
                log.warn("docker create for {} was stopped by a signal (exit code {})", containerName, created.exitCode());
                return JudgeSession.interruptedResult();
            }
            return cannotCreate(created);
        }

        Process attached;
        try {
            attached = dockerCli.startAttached(containerName);
        } catch (IOException e) {
            dockerCli.forceRemove(containerName);
            log.error("cannot start {}", containerName, e);
            return systemError(JudgeMessages.dockerNotRunnable(settings.dockerCommand(), e.getMessage()));
        }
        try (JudgeSession session = new JudgeSession(
                containerName, attached, dockerCli, settings.image(), request, limits)) {
            return session.run();
        } catch (RuntimeException e) {
            log.error("judging in {} failed", containerName, e);
            return systemError("채점기 내부 오류: " + e);
        }
    }

    /** Docker에 접속할 수 있고 채점 이미지가 있으면 true. 워커가 시작할 때 경고를 띄우는 데 쓴다(JudgeImageCheck). */
    public boolean isImageAvailable() {
        return dockerCli.imageExists(settings.image());
    }

    public DockerJudgeSettings settings() {
        return settings;
    }

    /**
     * {@code docker create}의 인자. 옵션마다 이유는 judge-images/java/README.md의 표에 있다.
     * 제한 값은 문제마다 달라서 {@link SandboxLimits}가 계산한다.
     *
     * <p>runner는 root로 돌지만 특권은 셋만 남긴다. SETUID와 SETGID는 제출 코드를 nobody로 바꿔서 띄우는 데,
     * KILL은 nobody가 된 제출 코드의 프로세스를 끝내는 데 쓴다. 제출 코드가 runner와 같은 사용자로 돌면 runner를
     * 멈추고 1번 프로세스의 stdout으로 가짜 결과를 보내 느린 풀이로도 AC를 받을 수 있었다.
     */
    List<String> createArguments(String containerName, SandboxLimits limits) {
        String memory = limits.memoryMb() + "m";
        return List.of(
                "create",
                "--interactive",
                "--rm",
                "--name", containerName,
                "--pull", "never",
                "--init",
                "--network", "none",
                "--ipc", "none",
                "--sysctl", "fs.mqueue.queues_max=0",
                // SysV IPC 객체(공유 메모리, 메시지 큐, 세마포어)를 하나도 만들 수 없게 한다. 만든 프로세스가 끝나도 남아서
                // 다음 테스트로 데이터를 넘길 수 있고, 이미지에 든 ipcmk나 perl로 순수 Java 제출도 만들 수 있다.
                "--sysctl", "kernel.shmmni=0",
                "--sysctl", "kernel.msgmni=0",
                "--sysctl", "kernel.sem=0 0 0 0",
                "--read-only",
                "--tmpfs", "/tmp:rw,nosuid,nodev,noexec,size=" + limits.tmpfsMb() + "m,mode=755",
                "--memory", memory,
                "--memory-swap", memory,
                "--cpus", "1",
                "--pids-limit", Integer.toString(SandboxLimits.PIDS_LIMIT),
                "--user", "0:0",
                "--cap-drop", "ALL",
                "--cap-add", "SETUID",
                "--cap-add", "SETGID",
                "--cap-add", "KILL",
                "--security-opt", "no-new-privileges",
                "--log-driver", "none",
                settings.image());
    }

    /** 정리할 때 이 이름으로 컨테이너를 찾는다. 테스트가 만든 컨테이너를 기억하려고 덮어쓸 수 있게 열어 둔다. */
    String newContainerName() {
        return "judge-" + UUID.randomUUID();
    }

    /** 문제에 맞는 제한. 테스트가 컴파일 제한이나 전체 제한 시간을 줄여 안전장치를 확인하려고 덮어쓸 수 있게 열어 둔다. */
    SandboxLimits limitsFor(ProblemDefinition problem) throws IOException {
        return SandboxLimits.of(problem);
    }

    private JudgeResult cannotCreate(DockerCli.Result created) {
        log.warn("docker create failed (exit code {}): {}", created.exitCode(), created.output());
        if (!created.started()) {
            return systemError(JudgeMessages.dockerNotRunnable(settings.dockerCommand(), created.output()));
        }
        String cause = dockerCli.explainFailure(settings.image());
        if (cause != null) {
            return systemError(cause);
        }
        return systemError("채점 컨테이너를 만들지 못했어요: " + created.output().lines().findFirst().orElse(""));
    }

    private static JudgeResult systemError(String message) {
        return new JudgeResult(Verdict.SYSTEM_ERROR, null, null,
                JudgeMessages.truncate(message, JudgeMessages.MAX_MESSAGE_BYTES));
    }
}
