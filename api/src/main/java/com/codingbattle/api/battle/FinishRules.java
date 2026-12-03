package com.codingbattle.api.battle;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 진행 중인 대결을 지금 끝낼지 정하는 규칙. 두 사람의 성적과 지금 시각만 보고 정하는 계산이라 Spring도 DB도 쓰지 않는다
 * (FinishRulesTest). 기권과 방 닫기는 요청으로 바로 정해지므로 여기서 다루지 않는다.
 *
 * <p>보는 순서:
 * <ol>
 *   <li>둘 다 맞혔으면 바로 끝낸다(BOTH_SOLVED). 맞힌 성적은 바뀌지 않으므로 더 기다릴 것이 없다. 시간이 끝난 뒤에
 *       채점이 끝났어도 정답 제출은 시간 안에 들어왔으므로 이 이유다.</li>
 *   <li>시간이 남았으면, 한 사람만 맞혔고 상대에게 채점 중인 제출이 없으며, 상대가 지금 바로 맞혀도 받을 점수(그 사람이
 *       받을 수 있는 가장 좋은 점수)가 맞힌 사람의 점수 이상일 때 끝낸다(OPPONENT_CANNOT_WIN). 점수가 같아도 먼저 맞힌
 *       쪽이 이기므로 "이상"이다. 상대에게 채점 중인 제출이 있으면 그것이 정답일 수 있어서 기다린다. 1초마다 도는
 *       스케줄러가 다시 확인한다.</li>
 *   <li>시간이 끝났으면(지금이 종료 시각에 닿았거나 이미 FINISHING이면), 채점 중인 제출이 하나라도 있는 동안은 결과를
 *       기다린다(FINISHING). 다 끝났으면 한 사람만 맞힌 경우 그 사람이, 아무도 못 맞힌 경우 무승부로 끝낸다(TIME_UP).</li>
 * </ol>
 */
final class FinishRules {

    private FinishRules() {
    }

    /**
     * @param status IN_PROGRESS 또는 FINISHING
     * @param endsAt 종료 시각
     * @param now    지금 시각
     */
    static Decision decide(BattleStatus status, Instant endsAt, Instant now, Standing first, Standing second) {
        if (first.solved() && second.solved()) {
            return new Finish(FinishReason.BOTH_SOLVED, winnerByScore(first, second));
        }
        boolean timeUp = status == BattleStatus.FINISHING || !now.isBefore(endsAt);
        if (!timeUp) {
            Standing solver = first.solved() ? first : second.solved() ? second : null;
            if (solver != null) {
                Standing other = solver == first ? second : first;
                if (!other.pending() && other.bestPossibleScore() >= solver.scoreOrThrow()) {
                    return new Finish(FinishReason.OPPONENT_CANNOT_WIN, solver.userId());
                }
            }
            return Decision.KEEP_GOING;
        }
        if (first.pending() || second.pending()) {
            return Decision.WAIT_FOR_JUDGING;
        }
        Long winner = first.solved() ? Long.valueOf(first.userId())
                : second.solved() ? Long.valueOf(second.userId()) : null;
        return new Finish(FinishReason.TIME_UP, winner);
    }

    /** 둘 다 맞혔을 때의 승자. 점수가 낮은 쪽, 같으면 먼저 맞힌 쪽이다. 맞힌 시각까지 같으면 무승부(null)다. */
    static @Nullable Long winnerByScore(Standing first, Standing second) {
        int byScore = Long.compare(first.scoreOrThrow(), second.scoreOrThrow());
        int bySolvedAt = first.outcome().solvedAt().compareTo(second.outcome().solvedAt());
        int comparison = byScore != 0 ? byScore : bySolvedAt;
        if (comparison == 0) {
            return null;
        }
        return comparison < 0 ? first.userId() : second.userId();
    }

    /**
     * 종료 조건을 볼 때의 참가자 한 명의 성적.
     *
     * @param outcome           제출을 훑은 결과({@link BattleScoring#evaluate})
     * @param score             맞혔으면 점수(초). 못 맞혔으면 null
     * @param bestPossibleScore 못 맞혔다면 지금 바로 맞힐 때 받을 점수(초). 지금까지 연 힌트(AI 힌트 포함)의 벌점이 들어 있다.
     *                          맞혔으면 보지 않는다
     */
    record Standing(long userId, BattleScoring.Outcome outcome, @Nullable Long score, long bestPossibleScore) {

        boolean solved() {
            return outcome.solved();
        }

        /** 채점이 끝나지 않은 제출이 있는지. */
        boolean pending() {
            return outcome.pending();
        }

        long scoreOrThrow() {
            if (score == null) {
                throw new IllegalStateException("User " + userId + " has not solved yet");
            }
            return score;
        }
    }

    /** 대결을 어떻게 할지. */
    sealed interface Decision permits Continue, Finish {

        /** 아직 끝내지 않는다. */
        Decision KEEP_GOING = new Continue(false);

        /** 시간은 끝났지만 채점 중인 제출이 있어 결과를 기다린다. IN_PROGRESS면 FINISHING으로 바꾼다. */
        Decision WAIT_FOR_JUDGING = new Continue(true);
    }

    /** @param timeUp 시간이 끝나 FINISHING이어야 하는지 */
    record Continue(boolean timeUp) implements Decision {
    }

    /** @param winnerUserId 이긴 사람. 무승부면 null */
    record Finish(FinishReason reason, @Nullable Long winnerUserId) implements Decision {
    }
}
