package com.codingbattle.api.battle;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 대결 참가자 한 명. battle_participants 행과 그 사람의 닉네임이다. AI 힌트의 글(ai_hint_md)은 읽지 않는다. 연 사람의 화면을
 * 만들 때만 따로 읽는다(BattleRepository#findAiHintText).
 *
 * <p>wrongCount, solvedAt, solvedSubmissionId, scoreSeconds는 제출에서 계산해 저장해 둔 성적이다. 채점 결과가 반영될
 * 때마다 심판({@link BattleReferee})이 지금 고른 끝내기 방법({@link BattleFinisher})으로 다시 계산해 바뀐 값만 고쳐 쓴다.
 *
 * @param host               방을 만든 사람인지
 * @param wrongCount         점수에 넣는 틀린 제출 수. 앞선 제출이 채점 중이면 그 앞까지만 센 값이다
 * @param hints              힌트를 연 시각(AI 힌트 포함)
 * @param aiHintRequestedAt  AI 힌트를 받는 중이면 그 요청이 시작한 시각. 아니면 null. 판정(점수, 종료 조건)에는 쓰지 않는다
 * @param solvedAt           점수에 들어간 정답 제출의 제출 시각. 못 맞혔으면 null
 * @param solvedSubmissionId 그 정답 제출. 못 맞혔으면 null
 * @param scoreSeconds       점수(초). 못 맞혔으면 null
 */
public record Participant(
        long userId,
        String nickname,
        boolean host,
        boolean ready,
        Instant joinedAt,
        int wrongCount,
        HintOpenings hints,
        @Nullable Instant aiHintRequestedAt,
        @Nullable Instant solvedAt,
        @Nullable Long solvedSubmissionId,
        @Nullable Integer scoreSeconds) {

    public boolean solved() {
        return solvedSubmissionId != null;
    }
}
