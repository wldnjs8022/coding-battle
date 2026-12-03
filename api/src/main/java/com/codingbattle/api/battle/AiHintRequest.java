package com.codingbattle.api.battle;

import com.codingbattle.api.submission.SubmitRequest;
import com.codingbattle.api.support.MaxUtf8Bytes;
import jakarta.validation.constraints.NotNull;

/**
 * AI 힌트 요청(POST /api/battles/{id}/ai-hint). 화면은 편집기에 지금 있는 코드를 보낸다. 대결 제출과 같은 크기(UTF-8로
 * 64KB)까지 받는다. 제출과 달리 비어 있어도 된다. 아직 아무것도 쓰지 않았다면 AI는 무엇부터 할지를 힌트로 준다.
 *
 * @param code 참가자의 지금 코드. 빈 문자열은 되고, 빠지면(null) 400이다
 */
public record AiHintRequest(
        @NotNull(message = CODE_MISSING)
        @MaxUtf8Bytes(value = SubmitRequest.MAX_CODE_BYTES, message = CODE_TOO_LARGE)
        String code) {

    static final String CODE_MISSING = "코드를 함께 보내 주세요. 비어 있어도 돼요.";

    static final String CODE_TOO_LARGE = "코드는 64KB까지 보낼 수 있어요.";
}
