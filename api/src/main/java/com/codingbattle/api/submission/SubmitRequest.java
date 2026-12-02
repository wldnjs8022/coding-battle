package com.codingbattle.api.submission;

import com.codingbattle.api.support.MaxUtf8Bytes;
import jakarta.validation.constraints.NotBlank;

/**
 * 연습 제출 요청. 언어는 아직 Java 21뿐이라 받지 않는다.
 *
 * @param problemSlug 문제의 slug (예: pair-sum)
 * @param code        Main 클래스가 든 Java 코드. 글자 수가 아니라 UTF-8 바이트 수로 64KB까지 받는다
 */
public record SubmitRequest(
        @NotBlank(message = PROBLEM_SLUG_REQUIRED)
        String problemSlug,

        @NotBlank(message = CODE_REQUIRED)
        @MaxUtf8Bytes(value = MAX_CODE_BYTES, message = CODE_TOO_LARGE)
        String code) {

    static final String PROBLEM_SLUG_REQUIRED = "문제를 골라 주세요.";

    /** 대결 제출(battle.BattleSubmitRequest)도 같은 규칙과 문장으로 검사하도록 공개한다. */
    public static final String CODE_REQUIRED = "코드를 입력해 주세요.";

    public static final String CODE_TOO_LARGE = "코드는 64KB까지 제출할 수 있어요.";

    public static final int MAX_CODE_BYTES = 64 * 1024;
}
