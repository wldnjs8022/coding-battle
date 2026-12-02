package com.codingbattle.api.battle;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 대결 참가자 한 명의 JSON(web/src/api/types.ts의 BattleParticipant). 대결 화면(BattleView)과 종료 소식(BATTLE_FINISHED)에
 * 들어간다. 상대에게도 보이는 값만 담는다.
 *
 * @param wrongCount   점수에 넣는 틀린 제출 수. 앞선 제출이 채점 중이면 그 앞까지만 센 값이다
 * @param hintsUsed    연 힌트 수(0~2)
 * @param solvedAt     점수에 들어간 정답 제출의 제출 시각. 못 맞혔으면 null
 * @param scoreSeconds 점수(초, 낮을수록 좋다). 못 맞혔으면 null
 */
public record ParticipantView(
        long userId,
        String nickname,
        boolean host,
        boolean ready,
        int wrongCount,
        int hintsUsed,
        boolean solved,
        @Nullable Instant solvedAt,
        @Nullable Integer scoreSeconds) {

    static ParticipantView from(Participant participant) {
        return new ParticipantView(
                participant.userId(),
                participant.nickname(),
                participant.host(),
                participant.ready(),
                participant.wrongCount(),
                participant.hints().count(),
                participant.solved(),
                participant.solvedAt(),
                participant.scoreSeconds());
    }
}
