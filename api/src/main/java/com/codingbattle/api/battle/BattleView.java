package com.codingbattle.api.battle;

import com.codingbattle.api.problem.ProblemSummaryResponse;
import com.codingbattle.api.submission.SubmissionStatus;
import com.codingbattle.common.judge.Verdict;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 대결 화면에 필요한 모든 것(web/src/api/types.ts의 BattleView). GET /api/battles/{id}와 상태를 바꾸는 대결 API 대부분이
 * 이것으로 답한다. 요청한 사람(me)을 기준으로 만든다. 상대의 제출은 판정만 보이고 코드, 실패한 테스트, 실행 시간은 빠진다.
 *
 * <p>화면은 남은 시간을 브라우저 시계가 아니라 serverNow로 계산한다. 응답을 받은 때의 브라우저 시각과 serverNow의 차이를
 * 서버 시계와의 어긋남으로 기억해 두고 쓴다.
 *
 * @param startsAt            시작 시각. 둘 다 준비하기 전(WAITING, CANCELLED)에는 null
 * @param endsAt              종료 시각. startsAt과 함께 정해진다
 * @param serverNow           이 응답을 만든 때의 서버 시각
 * @param opponent            상대. 아직 들어오지 않았으면 null
 * @param mySubmissions       내 대결 제출. 오래된 것부터
 * @param opponentSubmissions 상대의 대결 제출. 오래된 것부터
 * @param myHints             내가 연 힌트. 단계 순서이고 AI 힌트(3단계)가 있으면 맨 뒤다
 * @param aiHintRequestedAt   내 AI 힌트 요청이 답을 기다리는 중이면 그 요청이 시작한 시각. 아니면 null. 새로고침한 화면이
 *                            "받는 중"과 지난 초를 보여 줄 수 있게 한다. 버려진 요청(시작하고 AI 제한 시간 + 30초가 지났다)은
 *                            null이다
 * @param result              결과. FINISHED와 CANCELLED에서만 있다
 */
public record BattleView(
        long id,
        String inviteCode,
        BattleStatus status,
        ProblemSummaryResponse problem,
        @Nullable Instant startsAt,
        @Nullable Instant endsAt,
        Instant serverNow,
        Rules rules,
        ParticipantView me,
        @Nullable ParticipantView opponent,
        List<MySubmission> mySubmissions,
        List<OpponentSubmission> opponentSubmissions,
        List<BattleHint> myHints,
        @Nullable Instant aiHintRequestedAt,
        @Nullable Result result) {

    /**
     * 이 대결에 쓰는 규칙 값(설정 app.battle.*, app.ai-hint.*).
     *
     * @param hintPenaltySeconds   글 힌트 단계마다의 벌점(초). [1단계, 2단계]
     * @param hintCount            이 문제에 있는 글 힌트 수(많아야 2)
     * @param aiHintEnabled        AI 힌트를 쓸 수 있는지(app.ai-hint.enabled). false면 화면에 AI 힌트 버튼이 없다
     * @param aiHintPenaltySeconds AI 힌트의 벌점(초, app.battle.ai-hint-penalty)
     */
    public record Rules(
            long durationSeconds,
            long countdownSeconds,
            long wrongPenaltySeconds,
            List<Long> hintPenaltySeconds,
            int hintCount,
            boolean aiHintEnabled,
            long aiHintPenaltySeconds) {
    }

    /** 내 대결 제출. verdict, failedCase, timeMs는 채점이 끝나기 전에는 null이다. */
    public record MySubmission(
            long id,
            Instant submittedAt,
            SubmissionStatus status,
            @Nullable Verdict verdict,
            @Nullable String failedCase,
            @Nullable Integer timeMs) {

        static MySubmission from(BattleSubmission submission) {
            return new MySubmission(submission.id(), submission.submittedAt(), submission.status(),
                    submission.verdict(), submission.failedCase(), submission.timeMs());
        }
    }

    /** 상대의 대결 제출. 판정만 보인다. */
    public record OpponentSubmission(long id, Instant submittedAt, SubmissionStatus status, @Nullable Verdict verdict) {

        static OpponentSubmission from(BattleSubmission submission) {
            return new OpponentSubmission(
                    submission.id(), submission.submittedAt(), submission.status(), submission.verdict());
        }
    }

    /**
     * 끝난 대결의 결과.
     *
     * @param winnerUserId 이긴 사람. 무승부이거나 취소됐으면 null
     * @param finishedAt   FINISHED나 CANCELLED가 된 시각
     */
    public record Result(@Nullable Long winnerUserId, FinishReason finishReason, Instant finishedAt) {
    }
}
