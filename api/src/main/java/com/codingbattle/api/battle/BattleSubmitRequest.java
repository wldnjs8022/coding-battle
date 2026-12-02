package com.codingbattle.api.battle;

import com.codingbattle.api.submission.SubmitRequest;
import com.codingbattle.api.support.MaxUtf8Bytes;
import jakarta.validation.constraints.NotBlank;

/**
 * 대결 제출 요청(POST /api/battles/{id}/submissions). 문제는 대결이 정하므로 코드만 받는다. 규칙과 에러 문장은 연습 제출
 * ({@link SubmitRequest})과 같다.
 *
 * @param code Main 클래스가 든 Java 코드. UTF-8 바이트 수로 64KB까지 받는다
 */
public record BattleSubmitRequest(
        @NotBlank(message = SubmitRequest.CODE_REQUIRED)
        @MaxUtf8Bytes(value = SubmitRequest.MAX_CODE_BYTES, message = SubmitRequest.CODE_TOO_LARGE)
        String code) {
}
