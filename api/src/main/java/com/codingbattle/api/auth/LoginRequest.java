package com.codingbattle.api.auth;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * 로그인 요청. 로컬 공부용이라 비밀번호 없이 닉네임만 받는다.
 *
 * @param nickname 앞뒤 공백을 지운 뒤에 검사한다
 */
public record LoginRequest(
        @NotNull(message = NICKNAME_RULE)
        @Pattern(regexp = "[가-힣A-Za-z0-9_]{2,20}", message = NICKNAME_RULE)
        String nickname) {

    static final String NICKNAME_RULE = "닉네임은 2~20자의 한글, 영문, 숫자, _만 쓸 수 있어요.";

    public LoginRequest {
        // @Valid 검사는 객체를 만든 다음에 돈다. 그래서 공백을 지운 값이 검사를 받는다.
        if (nickname != null) {
            nickname = nickname.strip();
        }
    }
}
