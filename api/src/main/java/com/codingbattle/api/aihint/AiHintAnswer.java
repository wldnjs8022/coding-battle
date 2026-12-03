package com.codingbattle.api.aihint;

import java.time.Duration;

/**
 * AI가 준 답. 글은 아직 다듬기 전이다(코드 블록을 지우고 길이를 줄이는 일은 {@link AiHintText}가 한다).
 *
 * @param text          답의 글. 글 조각(text block)을 이어 붙인 것이다
 * @param model         답한 모델. 거절된 요청을 다른 모델이 대신 답했으면 그 모델이다
 * @param fallback      처음 고른 모델이 거절해서 다른 모델이 답했는지
 * @param inputTokens   보낸 토큰 수. 다른 모델로 넘어갔으면 거절된 시도까지 모든 시도를 더한 수다
 * @param outputTokens  받은 토큰 수(생각한 것 포함). inputTokens처럼 모든 시도를 더한 수다
 * @param latency       부르고 답을 받기까지 걸린 시간
 */
public record AiHintAnswer(
        String text, String model, boolean fallback, long inputTokens, long outputTokens, Duration latency) {
}
