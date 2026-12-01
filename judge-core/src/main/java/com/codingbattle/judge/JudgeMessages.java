package com.codingbattle.judge;

import java.nio.charset.StandardCharsets;

/**
 * {@link JudgeResult#message()}에 넣는, 사람에게 보여 줄 문구와 길이 제한.
 *
 * <p>SYSTEM_ERROR 문구는 한국어 설명 뒤에 원인(docker가 낸 오류 줄, 예외)을 그대로 붙이기도 한다. 이 화면을 보는
 * 사람이 곧 이 컴퓨터에서 Docker와 채점 이미지를 고칠 사람이라서, 고칠 단서를 남겨 둔다.
 */
final class JudgeMessages {

    /** JudgeResult.message의 최대 길이(UTF-8 바이트). CE의 컴파일러 출력과 SYSTEM_ERROR가 이만큼까지 쓴다. */
    static final int MAX_MESSAGE_BYTES = 2048;
    /** RE에서 보여 줄 예외 한 줄의 최대 길이. */
    static final int MAX_EXCEPTION_BYTES = 1024;

    static final String OUTPUT_LIMIT_EXCEEDED = "출력이 너무 많아요.";
    static final String COMPILE_TIMEOUT = "컴파일 시간이 너무 오래 걸려요.";
    static final String COMPILE_FAILED = "컴파일에 실패했어요.";
    static final String PACKAGE_DECLARED = "package 선언을 지워 주세요. 제출 코드는 package 없이 Main 클래스로 작성해야 해요.";
    static final String NO_MAIN_CLASS = "Main 클래스를 찾을 수 없어요. 클래스 이름을 Main으로 해 주세요.";
    /** runner 프로토콜의 안전 상한(1MB)이다. 사용자에게 알리는 제한은 api의 64KB(SubmitRequest)라서 api로는 여기까지 오지 않는다. */
    static final String SOURCE_TOO_LONG = "소스 코드가 너무 길어요. 1MB까지 받을 수 있어요.";
    static final String KILLED_FOR_MEMORY = "메모리를 너무 많이 써서 강제로 종료됐어요.";
    static final String DOCKER_UNREACHABLE = "Docker에 연결할 수 없어요. Docker Desktop이 켜져 있는지 확인해 주세요.";
    static final String INTERRUPTED = "채점이 중단됐어요.";
    static final String COMPILE_STAGE_STUCK = "컴파일 단계가 제한 시간 안에 끝나지 않았어요.";
    static final String JUDGE_STUCK = "채점이 제한 시간 안에 끝나지 않았어요.";

    private JudgeMessages() {
    }

    static String dockerNotRunnable(String dockerCommand, String reason) {
        return "docker 명령을 실행할 수 없어요(" + dockerCommand + "). Docker가 설치되어 있는지, 설정한 경로가 맞는지 확인해 주세요. "
                + reason;
    }

    static String imageMissing(String image) {
        return "채점 이미지가 없어요: " + image + ". 프로젝트 루트에서 ./gradlew :judge-core:buildJudgeImage 를 실행해 이미지를 만들어 주세요.";
    }

    static String imageOutdated(String image) {
        return "채점 이미지가 이 채점기와 맞지 않아요(옛 버전): " + image
                + ". 프로젝트 루트에서 ./gradlew :judge-core:buildJudgeImage 를 실행해 이미지를 다시 만들어 주세요.";
    }

    static String nonZeroExit(int exitCode) {
        return "종료 코드가 0이 아니에요: " + exitCode;
    }

    static String containerDiedDuringTest(int exitCode) {
        return "실행 중에 채점 환경이 비정상 종료됐어요(docker 종료 코드 " + exitCode + ").";
    }

    /** UTF-8로 maxBytes를 넘으면 글자가 깨지지 않는 자리에서 자르고 "…"를 붙인다. */
    static String truncate(String text, int maxBytes) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return text;
        }
        String ellipsis = "…";
        int cut = maxBytes - ellipsis.getBytes(StandardCharsets.UTF_8).length;
        // UTF-8에서 10xxxxxx 꼴의 바이트는 앞 글자에 이어지는 바이트다. 그 위치에서 자르면 글자가 깨진다.
        while (cut > 0 && (bytes[cut] & 0xC0) == 0x80) {
            cut--;
        }
        return new String(bytes, 0, cut, StandardCharsets.UTF_8) + ellipsis;
    }
}
