package com.codingbattle.api.aihint;

/**
 * AI에게서 쓸 만한 답을 받지 못했다. 시간 초과, 네트워크, API 에러, 거절(refusal), 중간에 끊긴 답이 모두 이것이다.
 * battle.AiHintService가 받아 아무것도 적지 않고 503(AI_HINT_FAILED)으로 답한다. 벌점은 없고 참가자가 다시 누르면 된다.
 *
 * <p>메시지는 로그에 남기는 영어 설명이다. 화면에는 나가지 않는다. 참가자의 코드나 힌트의 글은 넣지 않는다.
 */
public class AiHintFailedException extends RuntimeException {

    private final Reason reason;

    public AiHintFailedException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public AiHintFailedException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }

    /** 실패한 까닭. 로그와 테스트에서 가려 보는 데만 쓴다. 어느 것이든 화면에는 같은 503이다. */
    public enum Reason {
        /** 제한 시간 안에 답이 오지 않았다. */
        TIMEOUT,
        /** API에 닿지 못했거나 연결이 끊겼다. */
        NETWORK,
        /** API가 에러로 답했다(429, 5xx, 401 등). */
        API_ERROR,
        /** 모델이 답하기를 거절했다(stop_reason이 refusal). 다른 모델로 넘겨도 거절됐다는 뜻이다. */
        REFUSED,
        /** 답이 정상으로 끝나지 않았다(max_tokens 등 end_turn이 아닌 stop_reason). 잘린 글은 쓰지 않는다. */
        INCOMPLETE
    }
}
