package com.codingbattle.api.battle;

import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;

/**
 * AI의 답이 왔지만 적지 않을 때 던진다. 그사이 대결이 끝났거나(BATTLE_OVER), 시간이 다 됐거나, 이 사람이 맞혔거나
 * (ALREADY_SOLVED), 이 요청이 너무 오래 걸려 다음 요청에 자리를 내줬다(NO_MORE_HINTS, AI_HINT_FAILED). 던지기 전에 같은
 * 트랜잭션에서 이 요청의 받는 중 표시를 지운다. 다음 요청이 가져간 표시는 건드리지 않는다.
 *
 * <p>BattleService#recordAiHint는 이 예외로는 롤백하지 않는다(noRollbackFor). 그래서 표시를 지운 것은 커밋되고, 응답은 다른
 * ApiException처럼 그 에러 코드다(GlobalExceptionHandler). 기권의 FinishedBeforeForfeitException과 같은 방법이다. 이 예외가
 * 지나는 길(BattleService#recordAiHint까지)에 다른 트랜잭션 프록시를 두면 안 된다. 그 프록시가 예외를 보고 롤백만 하게 표시한다.
 */
final class AiHintRefusedException extends ApiException {

    AiHintRefusedException(ErrorCode errorCode) {
        super(errorCode);
    }
}
