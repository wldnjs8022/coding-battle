package com.codingbattle.api.battle;

import com.codingbattle.api.submission.SubmissionStatus;
import com.codingbattle.common.judge.Verdict;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * STOMP로 브라우저에 보내는 대결 소식. JSON의 모양은 web/src/api/types.ts의 BattleEvent와 같고, 모두 type과 battleId가 있다.
 * SUBMISSION_RESULT만 낸 사람의 /user/queue/submissions로, 나머지는 /topic/battles/{id}로 간다({@link BattleNotifier}).
 *
 * <p>브라우저는 소식으로 화면을 바꿔 그릴 뿐이고, 기준은 언제나 GET /api/battles/{id}다. 연결이 끊긴 동안 놓친 소식은
 * 다시 연결할 때 GET으로 맞춘다. 그래서 소식에는 화면을 고치는 데 필요한 값만 담는다.
 *
 * <p>레코드마다 type을 빼고 받는 생성자가 있다. 그것으로 만들면 type이 알맞게 채워진다.
 */
public sealed interface BattleMessage {

    Type type();

    long battleId();

    /** 소식의 종류. 이름이 JSON의 type에 그대로 들어간다. */
    enum Type {
        PLAYER_JOINED,
        PLAYER_READY,
        BATTLE_STARTED,
        OPPONENT_SUBMITTED,
        HINT_USED,
        SUBMISSION_RESULT,
        BATTLE_FINISHED
    }

    /** 상대가 초대 코드로 들어왔다. */
    record PlayerJoined(Type type, long battleId, long userId, String nickname) implements BattleMessage {

        PlayerJoined(long battleId, long userId, String nickname) {
            this(Type.PLAYER_JOINED, battleId, userId, nickname);
        }
    }

    /** 누가 준비를 눌렀다. */
    record PlayerReady(Type type, long battleId, long userId) implements BattleMessage {

        PlayerReady(long battleId, long userId) {
            this(Type.PLAYER_READY, battleId, userId);
        }
    }

    /** 둘 다 준비해서 시작 시각과 종료 시각이 정해졌다. serverNow는 화면이 서버 시계와의 어긋남을 다시 재는 데 쓴다. */
    record BattleStarted(Type type, long battleId, Instant startsAt, Instant endsAt, Instant serverNow, String problemSlug)
            implements BattleMessage {

        BattleStarted(long battleId, Instant startsAt, Instant endsAt, Instant serverNow, String problemSlug) {
            this(Type.BATTLE_STARTED, battleId, startsAt, endsAt, serverNow, problemSlug);
        }
    }

    /**
     * 누가 제출했다(PENDING, verdict는 null). 그 제출의 채점이 끝나면 한 번 더 온다(DONE, verdict). 토픽으로 가므로 낸
     * 사람도 받는다. 판정만 담고 코드, 실패한 테스트, 실행 시간은 담지 않는다.
     */
    record OpponentSubmitted(
            Type type, long battleId, long userId, long submissionId, Instant submittedAt, SubmissionStatus status,
            @Nullable Verdict verdict) implements BattleMessage {

        OpponentSubmitted(long battleId, long userId, long submissionId, Instant submittedAt, SubmissionStatus status,
                @Nullable Verdict verdict) {
            this(Type.OPPONENT_SUBMITTED, battleId, userId, submissionId, submittedAt, status, verdict);
        }
    }

    /**
     * 누가 level단계 힌트를 열었다. 1, 2는 글 힌트, 3({@link HintOpenings#AI_LEVEL})은 AI 힌트다. AI 힌트는 답을 받아 적은 뒤에
     * 한 번만 나간다(요청했을 때나 실패했을 때는 나가지 않는다). 힌트 본문은 연 사람만 응답으로 받고, 어느 소식에도 싣지 않는다.
     */
    record HintUsed(Type type, long battleId, long userId, int level) implements BattleMessage {

        HintUsed(long battleId, long userId, int level) {
            this(Type.HINT_USED, battleId, userId, level);
        }
    }

    /** 내 제출의 채점이 끝났다. 낸 사람에게만 간다. status는 늘 DONE이다. */
    record SubmissionResult(
            Type type, long battleId, long submissionId, SubmissionStatus status, Verdict verdict,
            @Nullable String failedCase, @Nullable Integer timeMs, @Nullable String message) implements BattleMessage {

        SubmissionResult(long battleId, long submissionId, Verdict verdict, @Nullable String failedCase,
                @Nullable Integer timeMs, @Nullable String message) {
            this(Type.SUBMISSION_RESULT, battleId, submissionId, SubmissionStatus.DONE, verdict, failedCase, timeMs,
                    message);
        }
    }

    /**
     * 대결이 끝났다(FINISHED) 또는 시작 전에 방이 닫혔다(CANCELLED). 두 사람의 마지막 성적을 함께 보낸다.
     *
     * @param winnerUserId 이긴 사람. 무승부이거나 취소됐으면 null
     */
    record BattleFinished(
            Type type, long battleId, BattleStatus status, @Nullable Long winnerUserId, FinishReason finishReason,
            List<ParticipantView> participants) implements BattleMessage {

        BattleFinished(long battleId, BattleStatus status, @Nullable Long winnerUserId, FinishReason finishReason,
                List<ParticipantView> participants) {
            this(Type.BATTLE_FINISHED, battleId, status, winnerUserId, finishReason, participants);
        }
    }
}
