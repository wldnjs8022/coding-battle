package com.codingbattle.api.battle;

import com.codingbattle.api.submission.SubmissionStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 참가자 한 명의 대결 성적을 매기는 규칙. Spring도 DB도 쓰지 않는 계산이라 규칙 하나하나를 단위 테스트로 확인한다
 * (BattleScoringTest).
 *
 * <p>점수(초, 낮을수록 좋다) = (정답 제출 시각 - 시작 시각)의 초(아래는 버림) + 틀린 수 × 틀린 벌점 + 힌트 벌점.
 * 시각은 채점이 끝난 때가 아니라 제출한 때다. 큐가 밀려 채점이 늦게 끝나도 불리해지지 않는다. 힌트 벌점에는 글 힌트(1, 2단계)와
 * AI 힌트(3단계)가 모두 들어가고, 셋 다 같은 규칙(정답 제출보다 먼저 연 것만)을 따른다.
 */
final class BattleScoring {

    /** 제출을 보는 순서. 제출 시각이 같으면 먼저 저장된(id가 작은) 것이 앞이다. */
    static final Comparator<BattleSubmission> SUBMISSION_ORDER =
            Comparator.comparing(BattleSubmission::submittedAt).thenComparingLong(BattleSubmission::id);

    private final long wrongPenaltySeconds;
    private final List<Long> hintPenaltySeconds;
    private final long aiHintPenaltySeconds;

    /**
     * @param wrongPenaltySeconds  틀린 제출 하나의 벌점(초)
     * @param hintPenaltySeconds   글 힌트 단계마다의 벌점(초). [1단계, 2단계]
     * @param aiHintPenaltySeconds AI 힌트의 벌점(초)
     */
    BattleScoring(long wrongPenaltySeconds, List<Long> hintPenaltySeconds, long aiHintPenaltySeconds) {
        if (hintPenaltySeconds.size() != BattleProperties.HINT_LEVELS) {
            throw new IllegalArgumentException("Need " + BattleProperties.HINT_LEVELS + " hint penalties");
        }
        this.wrongPenaltySeconds = wrongPenaltySeconds;
        this.hintPenaltySeconds = List.copyOf(hintPenaltySeconds);
        this.aiHintPenaltySeconds = aiHintPenaltySeconds;
    }

    static BattleScoring of(BattleProperties properties) {
        return new BattleScoring(
                properties.wrongPenaltySeconds(), properties.hintPenaltySeconds(), properties.aiHintPenaltySeconds());
    }

    /**
     * 한 사람의 제출을 오래된 것부터 훑어, 점수에 넣을 정답 제출과 그 앞의 틀린 수를 찾는다.
     *
     * <ul>
     *   <li>채점이 끝나지 않은(DONE이 아닌) 제출을 만나면 멈춘다. 그 제출이 정답일 수도 있어서, 그 뒤에 나온 결과는 아직
     *       셀 수 없다. 이때 틀린 수는 "지금까지 확실히 틀린 수"라서 나중에 더 늘 수 있다.</li>
     *   <li>AC를 만나면 맞힌 것이다. 그 제출의 제출 시각이 맞힌 시각이 되고, 그 뒤의 제출은 세지 않는다.</li>
     *   <li>WA, TLE, MLE, RE는 틀린 수에 넣는다. CE와 SYSTEM_ERROR는 벌점 없이 넘어간다.</li>
     * </ul>
     *
     * <p>채점 결과는 순서가 뒤바뀌어 올 수 있다. 먼저 낸 WA가 나중에 낸 AC보다 늦게 채점돼도, 다 채점된 뒤에 훑으면 그 WA는
     * AC 앞에 있으므로 틀린 수에 들어간다. 먼저 낸 제출이 아직 채점 중이면 나중에 낸 AC가 채점됐어도 아직 맞힌 것으로 치지
     * 않는다. 먼저 낸 제출이 AC일 수 있기 때문이다.
     *
     * @param submissions 한 사람의 대결 제출. 순서는 상관없다(여기서 제출 순서로 다시 정렬한다)
     */
    Outcome evaluate(List<BattleSubmission> submissions) {
        List<BattleSubmission> ordered = submissions.stream().sorted(SUBMISSION_ORDER).toList();
        boolean pending = ordered.stream().anyMatch(submission -> submission.status() != SubmissionStatus.DONE);
        int wrongCount = 0;
        for (BattleSubmission submission : ordered) {
            if (submission.status() != SubmissionStatus.DONE) {
                return new Outcome(wrongCount, null, null, pending);
            }
            switch (submission.verdict()) {
                case AC -> {
                    return new Outcome(wrongCount, submission.id(), submission.submittedAt(), pending);
                }
                case WA, TLE, MLE, RE -> wrongCount++;
                case CE, SYSTEM_ERROR -> {
                    // 코드를 실행해 보지도 못했거나(CE) 채점기 쪽 문제다(SYSTEM_ERROR). 벌점을 매기지 않는다.
                }
                case null -> throw new IllegalStateException("Submission " + submission.id() + " is DONE without a verdict");
            }
        }
        return new Outcome(wrongCount, null, null, pending);
    }

    /** 맞힌 사람의 점수(초). solved는 맞힌 결과여야 한다. */
    long score(Instant startsAt, Outcome solved, HintOpenings hints) {
        Instant solvedAt = solved.solvedAt();
        if (solvedAt == null) {
            throw new IllegalArgumentException("Not solved: " + solved);
        }
        return elapsedSeconds(startsAt, solvedAt) + solved.wrongCount() * wrongPenaltySeconds + hintPenalty(hints, solvedAt);
    }

    /**
     * 아직 못 맞힌 사람이 지금(now) 바로 맞힌다면 받을 점수(초). 그 사람이 앞으로 받을 수 있는 가장 좋은 점수다. 지금 낸
     * 제출이 맞더라도 제출 시각은 now보다 이를 수 없고, 지금까지 연 힌트와 틀린 수는 줄지 않기 때문이다.
     */
    long bestPossibleScore(Instant startsAt, Instant now, int wrongCount, HintOpenings hints) {
        return elapsedSeconds(startsAt, now) + wrongCount * wrongPenaltySeconds + hintPenalty(hints, now);
    }

    /**
     * at 또는 그보다 먼저 연 힌트의 벌점 합(초). 맞힌 사람이면 at이 정답 제출의 제출 시각이라서, 정답을 제출한 뒤 채점을
     * 기다리는 동안 연 힌트는 점수에 들어가지 않는다. AI 힌트를 연 시각은 답을 받아 적은 때라서, 요청은 정답을 내기 전에 했어도
     * 답이 정답 제출 뒤에 왔다면 들지 않는다. 그 정답에 도움이 될 수 없었기 때문이다.
     */
    long hintPenalty(HintOpenings hints, Instant at) {
        long penalty = 0;
        for (int level = 1; level <= BattleProperties.HINT_LEVELS; level++) {
            if (openedBy(hints.openedAt(level), at)) {
                penalty += hintPenaltySeconds.get(level - 1);
            }
        }
        if (openedBy(hints.ai(), at)) {
            penalty += aiHintPenaltySeconds;
        }
        return penalty;
    }

    private static boolean openedBy(@Nullable Instant openedAt, Instant at) {
        return openedAt != null && !openedAt.isAfter(at);
    }

    /** from에서 to까지 흐른 시간의 초. 초 아래는 버린다(1.9초는 1초). */
    static long elapsedSeconds(Instant from, Instant to) {
        // Duration.getSeconds()는 초 아래를 버린 값이다. 음수일 때도 더 작은 쪽으로 버린다(-0.5초는 -1초).
        return Duration.between(from, to).getSeconds();
    }

    /**
     * 제출을 훑은 결과.
     *
     * @param wrongCount         점수에 넣는 틀린 제출 수. 채점 중인 제출에서 멈췄으면 그 앞까지만 센 값이라 더 늘 수 있다
     * @param solvedSubmissionId 점수에 넣는 정답 제출. 아직 없으면 null
     * @param solvedAt           그 정답 제출의 제출 시각. 아직 없으면 null
     * @param pending            채점이 끝나지 않은 제출이 하나라도 있는지. 정답 제출 뒤에 낸 것도 센다
     */
    record Outcome(int wrongCount, @Nullable Long solvedSubmissionId, @Nullable Instant solvedAt, boolean pending) {

        boolean solved() {
            return solvedSubmissionId != null;
        }
    }
}
