package com.codingbattle.api.battle;

import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;

/**
 * 기권을 409(BATTLE_OVER)로 거절하는데, 그 기권의 트랜잭션이 쓴 끝내기는 커밋해야 할 때 던진다. 낙관적 락의 기권이 다시 매긴
 * 성적으로 종료 규칙이 이미 대결을 끝낸다는 것을 알면, 확인이 하듯 그 끝내기를 쓰고 이것을 던진다(OptimisticFinisher#forfeit).
 *
 * <p>BattleService#forfeit는 이 예외로는 롤백하지 않는다(noRollbackFor). 그래서 이 거절에는 늘 커밋된 끝내기가 있고, 종료
 * 소식은 그 커밋 뒤에 바로 나간다. 응답은 다른 BATTLE_OVER와 같다(GlobalExceptionHandler가 ApiException으로 받는다). 기권에서
 * BattleService#forfeit까지의 길에 다른 트랜잭션 프록시(@Transactional)를 두면 안 된다. 그 프록시가 이 예외를 보면 트랜잭션을
 * 롤백만 하게 표시해서, 바깥이 커밋하려 해도 끝내기가 롤백된다(UnexpectedRollbackException).
 */
final class FinishedBeforeForfeitException extends ApiException {

    FinishedBeforeForfeitException() {
        super(ErrorCode.BATTLE_OVER);
    }
}
