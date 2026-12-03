package com.codingbattle.api.battle;

import com.codingbattle.api.submission.SubmissionStatus;
import com.codingbattle.common.judge.Verdict;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * 동시성 테스트의 정답지. 같은 일(채점 결과, 기권, 제출, 1초마다 도는 확인)을 한 줄로 세워 하나씩 했을 때 나올 수 있는 끝
 * 상태를 모두 모은다. 동시에 한 결과는 그중 하나와 같아야 맞다(직렬 순서 중 하나와 같다).
 *
 * <p>끝내기 규칙은 실제 코드의 것({@link FinishRules}, {@link BattleScoring})을 그대로 쓴다. 여기서 보려는 것은 규칙이 맞는지가
 * 아니라(그건 FinishRulesTest와 BattleScoringTest가 본다), 동시에 한 일이 어떤 순서로 하나씩 한 것과 같은지다.
 *
 * <p>모형:
 * <ul>
 *   <li>확인(스케줄러)은 아무 때나 몇 번이든 할 수 있다. 진행 중인 대결의 성적을 다시 매기고 끝내기 규칙대로 끝내거나
 *       FINISHING으로 바꾼다.</li>
 *   <li>채점 결과는 그 제출을 DONE으로 바꾸고, 대결이 진행 중이면 바로 확인한다. 같은 결과가 또 오면 아무 일도 없다.</li>
 *   <li>기권은 IN_PROGRESS이고 종료 시각 전이면 끝내고(상대 승), 아니면 거절된다.</li>
 *   <li>제출은 IN_PROGRESS이고 시작 시각과 종료 시각 사이이고 아직 맞히지 않았으면 받는다.</li>
 *   <li>일을 모두 한 뒤 확인을 한 번 더 한다(실제로는 1초 뒤의 스케줄러). 테스트도 판이 끝나면 확인을 한 번 더 한다.</li>
 * </ul>
 * 끝난 대결의 성적은 끝난 때의 것으로 굳는다. 끝 상태에는 대결의 상태, 이유, 승자뿐 아니라 받아들여진 기권, 대결의 제출
 * (받은 제출과 판정), 두 사람의 성적까지 들어간다. 그래서 "시간 안에 받은 제출이 DB에 있는데 그것을 무시한 TIME_UP"은 어떤
 * 순서로도 나오지 않는다. 그 순서에서는 제출이 거절돼 DB에 없기 때문이다.
 */
final class SerialOracle {

    private final BattleScoring scoring;
    private final Instant startsAt;
    private final Instant endsAt;
    private final Instant now;
    private final long host;
    private final long guest;

    /**
     * @param now 확인, 채점 결과, 기권이 보는 시각(판마다 하나로 고정한다). 제출은 자기 시각을 따로 갖는다
     */
    SerialOracle(BattleScoring scoring, Instant startsAt, Instant endsAt, Instant now, long host, long guest) {
        this.scoring = scoring;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.now = now;
        this.host = host;
        this.guest = guest;
    }

    /** 대결이 끝 상태에서 어땠는지. 실제로 한 결과도 같은 모양으로 만들어 비교한다. */
    record Outcome(
            BattleStatus status,
            @Nullable FinishReason reason,
            @Nullable Long winnerUserId,
            @Nullable Long forfeitedBy,
            List<SubmissionState> submissions,
            List<Standing> participants) {
    }

    /** 제출 하나의 끝 상태. 채점 중(PENDING, JUDGING)이면 done은 false이고 verdict는 null이다. */
    record SubmissionState(long id, long userId, boolean done, @Nullable Verdict verdict) {

        static SubmissionState of(BattleSubmission submission) {
            boolean done = submission.status() == SubmissionStatus.DONE;
            return new SubmissionState(submission.id(), submission.userId(), done, done ? submission.verdict() : null);
        }
    }

    /** 참가자 한 명의 성적. battle_participants에 적힌 값과 같은 것이다. */
    record Standing(long userId, int wrongCount, boolean solved, @Nullable Integer scoreSeconds) {

        static Standing of(Participant participant) {
            return new Standing(participant.userId(), participant.wrongCount(), participant.solved(),
                    participant.scoreSeconds());
        }
    }

    /** 한 줄로 세울 일. 확인은 따로 적지 않는다(아무 때나 몇 번이든 할 수 있다고 본다). */
    sealed interface Op permits Judge, Forfeit, Submit {
    }

    /** 채점 결과(DONE). */
    record Judge(long submissionId, Verdict verdict) implements Op {
    }

    /** userId의 기권. */
    record Forfeit(long userId) implements Op {
    }

    /** userId가 at에 낸 제출. 받으면 id가 submissionId인 채점 중인 제출이 생긴다. */
    record Submit(long submissionId, long userId, Instant at) implements Op {
    }

    /**
     * 처음 상태에서 ops를 모든 순서로(사이사이 확인을 넣거나 빼며) 해 보고, 나올 수 있는 끝 상태를 모은다.
     *
     * @param status      처음 대결의 상태(IN_PROGRESS나 FINISHING)
     * @param submissions 처음 대결의 제출
     */
    Set<Outcome> outcomes(BattleStatus status, List<BattleSubmission> submissions, List<Op> ops) {
        Set<Outcome> results = new HashSet<>();
        State initial = new State(status, null, null, null, sorted(submissions), null);
        explore(initial, List.copyOf(ops), results, new HashSet<>());
        return results;
    }

    private void explore(State state, List<Op> remaining, Set<Outcome> results, Set<Node> seen) {
        if (!seen.add(new Node(state, remaining))) {
            return;
        }
        if (remaining.isEmpty()) {
            results.add(outcomeOf(review(state)));
            return;
        }
        State reviewed = review(state);
        if (!reviewed.equals(state)) {
            explore(reviewed, remaining, results, seen);
        }
        for (int i = 0; i < remaining.size(); i++) {
            List<Op> rest = new ArrayList<>(remaining);
            Op op = rest.remove(i);
            explore(apply(state, op), List.copyOf(rest), results, seen);
        }
    }

    private State apply(State state, Op op) {
        return switch (op) {
            case Judge judge -> judge(state, judge);
            case Forfeit forfeit -> forfeit(state, forfeit);
            case Submit submit -> submit(state, submit);
        };
    }

    private State judge(State state, Judge judge) {
        List<BattleSubmission> submissions = new ArrayList<>();
        boolean changed = false;
        for (BattleSubmission submission : state.submissions()) {
            if (submission.id() == judge.submissionId() && submission.status() != SubmissionStatus.DONE) {
                submissions.add(new BattleSubmission(submission.id(), submission.userId(), submission.submittedAt(),
                        SubmissionStatus.DONE, judge.verdict(), null, null));
                changed = true;
            } else {
                submissions.add(submission);
            }
        }
        if (!changed) {
            return state; // 이미 반영된 결과이거나, 이 순서에서는 받지 않은 제출이다.
        }
        State judged = state.withSubmissions(submissions);
        return judged.status().isRunning() ? review(judged) : judged;
    }

    private State forfeit(State state, Forfeit forfeit) {
        if (state.status() != BattleStatus.IN_PROGRESS || !now.isBefore(endsAt)) {
            return state; // 거절(BATTLE_OVER)
        }
        long winner = forfeit.userId() == host ? guest : host;
        return state.finished(FinishReason.FORFEIT, winner, forfeit.userId(), standings(state));
    }

    private State submit(State state, Submit submit) {
        boolean open = state.status() == BattleStatus.IN_PROGRESS
                && !submit.at().isBefore(startsAt) && submit.at().isBefore(endsAt)
                && !outcomeOf(state, submit.userId()).solved();
        if (!open) {
            return state; // 거절. 이 순서에서는 이 제출이 DB에 없다.
        }
        List<BattleSubmission> submissions = new ArrayList<>(state.submissions());
        submissions.add(new BattleSubmission(submit.submissionId(), submit.userId(), submit.at(), SubmissionStatus.PENDING,
                null, null, null));
        return state.withSubmissions(sorted(submissions));
    }

    /** 확인 한 번. 진행 중이면 끝내기 규칙대로 끝내거나 FINISHING으로 바꾼다. */
    private State review(State state) {
        if (!state.status().isRunning()) {
            return state;
        }
        FinishRules.Decision decision = FinishRules.decide(
                state.status(), endsAt, now, standingFor(state, host), standingFor(state, guest));
        if (decision instanceof FinishRules.Finish finish) {
            return state.finished(finish.reason(), finish.winnerUserId(), null, standings(state));
        }
        if (decision instanceof FinishRules.Continue next && next.timeUp() && state.status() == BattleStatus.IN_PROGRESS) {
            return state.withStatus(BattleStatus.FINISHING);
        }
        return state;
    }

    private FinishRules.Standing standingFor(State state, long userId) {
        BattleScoring.Outcome outcome = outcomeOf(state, userId);
        Long score = outcome.solved() ? scoring.score(startsAt, outcome, HintOpenings.NONE) : null;
        long bestPossible = scoring.bestPossibleScore(startsAt, now, outcome.wrongCount(), HintOpenings.NONE);
        return new FinishRules.Standing(userId, outcome, score, bestPossible);
    }

    private BattleScoring.Outcome outcomeOf(State state, long userId) {
        return scoring.evaluate(state.submissions().stream().filter(s -> s.userId() == userId).toList());
    }

    /** 지금 제출로 매긴 두 사람의 성적(방장 먼저). 실제로는 결과를 반영할 때마다 이렇게 적어 둔다. */
    private List<Standing> standings(State state) {
        List<Standing> standings = new ArrayList<>(2);
        for (long userId : List.of(host, guest)) {
            BattleScoring.Outcome outcome = outcomeOf(state, userId);
            Long score = outcome.solved() ? scoring.score(startsAt, outcome, HintOpenings.NONE) : null;
            standings.add(new Standing(userId, outcome.wrongCount(), outcome.solved(),
                    score == null ? null : Math.toIntExact(score)));
        }
        return standings;
    }

    private Outcome outcomeOf(State state) {
        List<Standing> participants = state.frozen() != null ? state.frozen() : standings(state);
        return new Outcome(state.status(), state.reason(), state.winner(), state.forfeitedBy(),
                summaryOf(state.submissions()), participants);
    }

    /** 제출들의 끝 상태. id 순서다. */
    static List<SubmissionState> summaryOf(List<BattleSubmission> submissions) {
        return submissions.stream()
                .sorted(Comparator.comparingLong(BattleSubmission::id))
                .map(SubmissionState::of)
                .toList();
    }

    private static List<BattleSubmission> sorted(List<BattleSubmission> submissions) {
        return submissions.stream().sorted(Comparator.comparingLong(BattleSubmission::id)).toList();
    }

    /** 사람이 읽기 좋은 모양(실패 메시지용). */
    static String describe(Set<Outcome> outcomes) {
        return outcomes.stream().map(Object::toString).collect(Collectors.joining("\n  ", "\n  ", ""));
    }

    /**
     * 모형의 상태 하나.
     *
     * @param forfeitedBy 기권이 받아들여졌으면 기권한 사람
     * @param frozen      끝났을 때 굳은 두 사람의 성적. 진행 중이면 null
     */
    private record State(
            BattleStatus status,
            @Nullable FinishReason reason,
            @Nullable Long winner,
            @Nullable Long forfeitedBy,
            List<BattleSubmission> submissions,
            @Nullable List<Standing> frozen) {

        State withStatus(BattleStatus newStatus) {
            return new State(newStatus, reason, winner, forfeitedBy, submissions, frozen);
        }

        State withSubmissions(List<BattleSubmission> newSubmissions) {
            return new State(status, reason, winner, forfeitedBy, List.copyOf(newSubmissions), frozen);
        }

        State finished(FinishReason finishReason, @Nullable Long winnerUserId, @Nullable Long forfeiter,
                List<Standing> standings) {
            return new State(BattleStatus.FINISHED, finishReason, winnerUserId, forfeiter, submissions, standings);
        }
    }

    private record Node(State state, List<Op> remaining) {
    }

    /**
     * 실제로 한 결과를 정답지와 같은 모양으로 만든다.
     *
     * @param participants 대결의 참가자. 방장이 먼저다(BattleRepository#findParticipants의 순서)
     */
    static Outcome actual(Battle battle, @Nullable Long forfeitedBy, List<BattleSubmission> submissions,
            List<Participant> participants) {
        return new Outcome(battle.status(), battle.finishReason(), battle.winnerUserId(), forfeitedBy,
                summaryOf(submissions), participants.stream().map(Standing::of).toList());
    }
}
