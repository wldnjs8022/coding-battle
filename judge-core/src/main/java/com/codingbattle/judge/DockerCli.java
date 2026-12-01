package com.codingbattle.judge;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * docker 명령을 실행한다. {@link #startAttached}만 IOException을 던진다. 나머지는 docker를 실행하지 못하거나 명령이
 * 실패해도 예외를 던지지 않고 결과로 알려 준다(run은 {@link Result}, imageExists는 false). 그래서 정리하는 코드
 * ({@link #forceRemove})를 예외 걱정 없이 부를 수 있다.
 *
 * <p>금방 끝나는 명령(create, rm, image inspect, version)은 호출한 스레드가 인터럽트되어도 끝까지(최대 30초)
 * 기다린다. 예를 들어 docker create를 도중에 버리면 데몬이 컨테이너를 만들었는지 알 수 없게 되고, 정리용 docker rm을
 * 도중에 버리면 컨테이너가 남는다. 인터럽트 표시는 지우지 않고 그대로 둔다.
 */
final class DockerCli {

    private static final long TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final int OUTPUT_LIMIT_BYTES = 8 * 1024;

    /**
     * 명령 하나의 결과.
     *
     * @param started  docker 실행 파일을 실행할 수 있었는지. false면 output에 그 이유가 있다
     * @param exitCode 종료 코드. 실행하지 못했거나 시간 안에 끝나지 않았으면 -1
     * @param output   stdout과 stderr를 합친 앞부분(8KB). docker create면 컨테이너 ID나 오류 메시지다
     */
    record Result(boolean started, int exitCode, String output) {

        boolean succeeded() {
            return started && exitCode == 0;
        }
    }

    private final String dockerCommand;

    DockerCli(String dockerCommand) {
        this.dockerCommand = dockerCommand;
    }

    Result run(List<String> arguments) {
        List<String> command = new ArrayList<>();
        command.add(dockerCommand);
        command.addAll(arguments);
        Process process;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException e) {
            return new Result(false, -1, e.getMessage());
        }
        try (InputStream output = process.getInputStream()) {
            process.getOutputStream().close(); // 입력은 없다
            if (!waitUninterruptibly(process)) {
                process.destroyForcibly();
                return new Result(true, -1, "docker " + arguments.getFirst() + " did not finish in time");
            }
            // 끝난 뒤에 읽는다. 컨테이너 ID나 오류 메시지 몇 줄이라 파이프에 다 들어 있다.
            String text = new String(output.readNBytes(OUTPUT_LIMIT_BYTES), StandardCharsets.UTF_8);
            return new Result(true, process.exitValue(), text.strip());
        } catch (IOException e) {
            return new Result(true, -1, e.getMessage());
        }
    }

    /** {@code docker start -a -i}: 만들어 둔 컨테이너를 시작하고 stdin, stdout, stderr를 이 프로세스에 붙인다. */
    Process startAttached(String containerName) throws IOException {
        return new ProcessBuilder(dockerCommand, "start", "--attach", "--interactive", containerName).start();
    }

    /** Docker 데몬에 접속할 수 있고 이미지가 있으면 true. */
    boolean imageExists(String image) {
        return run(List.of("image", "inspect", "--format", "{{.Id}}", image)).succeeded();
    }

    /** 컨테이너를 강제로 끝내고 지운다. 이미 없으면 아무 일도 하지 않는다. */
    void forceRemove(String containerName) {
        run(List.of("rm", "--force", containerName));
    }

    /**
     * docker 명령이 실패했을 때 흔한 원인을 차례로 확인해 사람에게 보여 줄 문구를 돌려준다. 원인을 모르면 null.
     * 데몬이 꺼져 있으면 docker version이 서버 정보를 얻지 못해 실패한다.
     */
    String explainFailure(String image) {
        if (!run(List.of("version", "--format", "{{.Server.Version}}")).succeeded()) {
            return JudgeMessages.DOCKER_UNREACHABLE;
        }
        if (!imageExists(image)) {
            return JudgeMessages.imageMissing(image);
        }
        return null;
    }

    private static boolean waitUninterruptibly(Process process) {
        long deadline = System.nanoTime() + TIMEOUT_NANOS;
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true; // 끝까지 기다리고, 표시는 마지막에 되살린다
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
