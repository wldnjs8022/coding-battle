package com.codingbattle.api.battle;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * battles 행 하나. 대결은 JPA 엔티티 없이 SQL로 다룬다({@link BattleRepository}). 상태를 바꾸는 일이 모두 "행을 잠그고
 * 읽은 뒤 조건부 UPDATE"라서, 엔티티를 고쳐 두었다가 커밋 때 UPDATE가 나가는 JPA 방식보다 SQL이 그대로 보이는 편이 낫다.
 *
 * @param startsAt     시작 시각. 둘 다 준비하기 전(WAITING, CANCELLED)에는 null
 * @param endsAt       종료 시각. startsAt과 함께 정해진다
 * @param finishedAt   FINISHED나 CANCELLED가 된 시각
 * @param winnerUserId 이긴 사람. 무승부, 취소, 아직 끝나지 않았으면 null
 * @param finishReason 끝난 이유. 아직 끝나지 않았으면 null
 */
public record Battle(
        long id,
        String inviteCode,
        long problemId,
        BattleStatus status,
        Instant createdAt,
        @Nullable Instant startsAt,
        @Nullable Instant endsAt,
        @Nullable Instant finishedAt,
        @Nullable Long winnerUserId,
        @Nullable FinishReason finishReason) {
}
