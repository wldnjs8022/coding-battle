package com.codingbattle.api.submission;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 진짜 채점 워커(judge-worker의 bootJar)를 자식 JVM으로 띄우고 끄는 테스트 도구. jar 경로는 Gradle이 시스템 속성
 * worker.jar로 넘겨 준다(api/build.gradle). 워커가 찍는 로그는 파일로 받아서, 테스트가 읽어 보고 사람도 나중에 열어 볼 수 있다.
 *
 * <p>워커를 끄는 방법은 둘이다. {@link #kill()}은 kill -9와 같아서 워커가 아무 정리도 하지 못하고 죽는다.
 * {@link #stop()}은 kill &lt;pid&gt;와 같아서 워커가 하던 채점을 마무리하고 스스로 꺼진다.
 */
final class JudgeWorkerProcess {

    /** kill &lt;pid&gt;를 받은 워커가 꺼지기를 기다리는 시간. 워커는 채점 중인 요청을 30초까지 기다려 준 뒤 꺼진다. */
    private static final long STOP_TIMEOUT_SECONDS = 60;

    private final Process process;
    private final Path logFile;

    private JudgeWorkerProcess(Process process, Path logFile) {
        this.process = process;
        this.logFile = logFile;
    }

    /**
     * 워커를 띄운다. 다 뜰 때까지 기다리지는 않는다. 그동안 채점 요청은 큐에서 기다린다.
     *
     * @param logFile   워커의 표준 출력과 표준 에러를 받을 파일. 있으면 덮어쓴다
     * @param arguments 워커에 넘길 Spring Boot 설정(예: --spring.rabbitmq.port=5672)
     */
    static JudgeWorkerProcess start(Path logFile, List<String> arguments) throws IOException {
        String jar = System.getProperty("worker.jar");
        if (jar == null) {
            throw new IllegalStateException("System property worker.jar is not set. Run this test with Gradle "
                    + "(./gradlew :api:test), which builds judge-worker's bootJar and passes its path.");
        }
        Files.createDirectories(logFile.toAbsolutePath().getParent());
        List<String> command = new ArrayList<>();
        // 테스트를 돌리는 JVM과 같은 java로 띄운다. PATH의 java는 다른 버전일 수 있다.
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-jar");
        command.add(jar);
        command.addAll(arguments);
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(logFile.toFile())
                .start();
        // 테스트 JVM이 워커를 끄지 못한 채 꺼져도(예: 누가 kill <pid>로 끄거나 System.exit가 불렸다) 워커가 혼자 남지 않게
        // 한다. 혼자 남은 워커는 사라진 RabbitMQ에 몇 초마다 다시 붙어 보며 로그를 끝없이 쌓는다. 꺼지는 중이라 기다려 줄
        // 수 없으므로 kill -9로 끈다. 이미 꺼진 워커면 아무 일도 하지 않는다. 테스트 JVM이 kill -9로 죽으면 이 훅도
        // 돌지 못한다.
        Runtime.getRuntime().addShutdownHook(new Thread(process::destroyForcibly, "stop-judge-worker-" + process.pid()));
        return new JudgeWorkerProcess(process, logFile);
    }

    boolean isAlive() {
        return process.isAlive();
    }

    Path logFile() {
        return logFile;
    }

    /** 지금까지 찍힌 로그 전부. 출력을 파일로 바로 보내므로 kill -9로 죽은 뒤에도 죽기 직전까지의 줄이 남아 있다. */
    String log() {
        try {
            return Files.readString(logFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 이 워커가 지금 채점하고 있는 컨테이너의 이름. 채점기(DockerJudge)는 컨테이너를 judge-&lt;uuid&gt;로 만든 뒤
     * {@code docker start --attach judge-<uuid>}를 자식 프로세스로 띄워 붙어 있으므로, 워커의 자식 프로세스 가운데 그 명령의
     * 인자에서 읽는다. 같은 컴퓨터에서 다른 테스트(judge-core)가 만든 judge- 컨테이너와 헷갈리지 않는다.
     *
     * <p>만들기만 하고(docker create) 아직 시작하지 않은 컨테이너는 들어 있지 않다. 그 사이에 워커를 kill -9 하면 컨테이너는
     * 시작되지 않은 채 남고, --rm은 시작했다가 끝난 컨테이너만 지우므로 저절로 사라지지 않는다. 그래서 테스트는 이 목록에
     * 컨테이너가 보인 뒤에 워커를 죽인다.
     */
    Set<String> judgeContainers() {
        return process.descendants()
                .map(child -> child.info().arguments().map(List::of).orElse(List.of()))
                .filter(arguments -> arguments.containsAll(List.of("start", "--attach")))
                .flatMap(arguments -> arguments.stream().filter(argument -> argument.startsWith("judge-")))
                .collect(Collectors.toSet());
    }

    /**
     * kill -9. 워커는 결과를 보내지도, 요청을 ack하지도, 채점 컨테이너를 지우지도 못하고 그 자리에서 죽는다.
     * Unix에서 {@link Process#destroyForcibly()}는 SIGKILL을 보낸다.
     *
     * @return 죽는 순간 이 워커가 쓰던 채점 컨테이너. 워커가 죽어도 컨테이너는 혼자 남아 채점을 마저 한다
     */
    Set<String> kill() throws InterruptedException {
        Set<String> containers = judgeContainers();
        process.destroyForcibly();
        process.waitFor();
        return containers;
    }

    /**
     * kill &lt;pid&gt;. Unix에서 {@link Process#destroy()}는 SIGTERM을 보낸다. 워커는 새 요청을 그만 받고 채점 중인 요청을
     * 마무리한 뒤 꺼진다. 정해 둔 시간 안에 꺼지지 않으면 kill -9로 끈다. 이미 꺼진 워커면 아무것도 하지 않는다.
     *
     * @return 끄라고 한 순간 이 워커가 쓰던 채점 컨테이너
     */
    Set<String> stop() throws InterruptedException {
        if (!process.isAlive()) {
            return Set.of();
        }
        Set<String> containers = judgeContainers();
        process.destroy();
        if (!process.waitFor(STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            process.waitFor();
        }
        return containers;
    }

    /**
     * 이 컴퓨터에 있는 judge- 컨테이너 이름 전부(docker ps -a --filter name=judge-). 다른 테스트가 만든 것도 섞여 있다.
     */
    static Set<String> allJudgeContainers() {
        try {
            Process ps = new ProcessBuilder("docker", "ps", "-a", "--filter", "name=judge-", "--format", "{{.Names}}")
                    .redirectErrorStream(true)
                    .start();
            String output = new String(ps.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!ps.waitFor(30, TimeUnit.SECONDS) || ps.exitValue() != 0) {
                throw new IllegalStateException("docker ps failed: " + output);
            }
            return output.lines().filter(line -> !line.isBlank()).collect(Collectors.toSet());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Override
    public String toString() {
        return "judge-worker (pid " + process.pid() + ", log " + logFile.toAbsolutePath() + ")";
    }
}
