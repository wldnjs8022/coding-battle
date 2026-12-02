package com.codingbattle.api.battle;

import com.codingbattle.api.battle.BattleMessage.BattleFinished;
import com.codingbattle.api.battle.BattleMessage.OpponentSubmitted;
import com.codingbattle.api.battle.BattleMessage.SubmissionResult;
import com.codingbattle.api.battle.BattleRepository.JudgedSubmission;
import com.codingbattle.api.submission.SubmissionJudgedEvent;
import com.codingbattle.api.submission.SubmissionStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 진행 중인 대결의 심판. 제출에서 두 사람의 성적을 다시 매기고, 종료 조건({@link FinishRules})이 맞으면 대결을 끝낸다.
 *
 * <p>세 곳에서 부른다. 모두 대결 행을 잠근 트랜잭션 안에서 {@link #review}를 부른다.
 * <ul>
 *   <li>채점 결과가 처음 반영될 때({@link #onSubmissionJudged}). 둘 다 맞혔으면 스케줄러를 기다리지 않고 바로 끝낸다.</li>
 *   <li>1초마다 도는 스케줄러(BattleTicker → {@link #checkInNewTransaction}). 시간이 흘러서만 맞는 조건(시간 종료,
 *       상대가 이제 더는 이길 수 없음)은 아무 요청이 없어도 여기서 잡힌다.</li>
 *   <li>힌트를 열 때(BattleService). 힌트 벌점으로 상대의 조기 종료 조건이 바로 맞을 수 있다.</li>
 * </ul>
 *
 * <p>끝내는 일은 조건부 UPDATE({@link BattleRepository#finish})로 한다. 1행을 바꾼 트랜잭션만 종료 소식을 보낸다. 기권과
 * 동시에 맞힘처럼 여러 곳이 한꺼번에 끝내려 해도, 대결 행의 잠금이 줄을 세우고 조건부 UPDATE가 두 번째부터는 0행을 바꾸므로
 * 종료 소식은 한 번만 나가고 승자도 하나로 정해진다.
 */
@Component
public class BattleReferee {

    private static final Logger log = LoggerFactory.getLogger(BattleReferee.class);

    private final BattleRepository repository;
    private final BattleNotifier notifier;
    private final BattleClock clock;
    private final BattleScoring scoring;
    private final TransactionTemplate readCommitted;

    public BattleReferee(BattleRepository repository, BattleNotifier notifier, BattleClock clock,
            BattleProperties properties, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.notifier = notifier;
        this.clock = clock;
        this.scoring = BattleScoring.of(properties);
        this.readCommitted = new TransactionTemplate(transactionManager);
        this.readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /**
     * 대결 하나를 자기 트랜잭션에서 확인한다. 스케줄러가 대결마다 부른다. 대결마다 트랜잭션을 나누어서, 한 대결이 실패하거나
     * 잠금을 기다려도 다른 대결의 확인이 함께 롤백되거나 오래 묶이지 않게 한다.
     */
    public void checkInNewTransaction(long battleId) {
        readCommitted.executeWithoutResult(status -> {
            Battle battle = repository.lock(battleId).orElse(null);
            // 목록을 읽은 뒤 잠그기 전에 다른 트랜잭션이 끝냈을 수 있다. 잠근 뒤의 상태를 본다.
            if (battle != null && battle.status().isRunning()) {
                review(battle, clock.now());
            }
        });
    }

    /**
     * 채점 결과가 처음 반영됐다. 결과를 쓴 트랜잭션(JudgeResultService) 안에서 불리므로 결과와 이 일은 함께 커밋되거나 함께
     * 롤백된다(MANDATORY: 트랜잭션 밖에서 불리면 예외).
     *
     * <p>예상할 수 있는 경우(연습 제출, 이미 끝난 대결)에는 예외를 던지지 않고 돌아간다. 여기서 예외를 던지면 결과도 롤백되고
     * judge.result의 메시지가 다시 배달되는데, 같은 이유로 매번 실패하면 열한 번째 실패에서 judge.result.dlq로 간다. 그러면
     * 그 제출은 api를 다시 켤 때까지 채점 중으로 남는다(2단계에서 배운 것). DB에 쓰지 못하는 것 같은 진짜 장애만 예외로 올려
     * 보내 다시 배달되게 한다.
     */
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void onSubmissionJudged(SubmissionJudgedEvent event) {
        // 이 트랜잭션이 방금 결과를 쓴 제출 행이다. 어느 대결의 제출인지 알아야 그 대결을 잠글 수 있어서 이것만 먼저 읽는다.
        JudgedSubmission submission = repository.findJudgedSubmission(event.submissionId()).orElse(null);
        if (submission == null || submission.battleId() == null) {
            return; // 연습 제출
        }
        long battleId = submission.battleId();
        // 대결의 다른 것(참가자, 다른 제출)을 읽기 전에 대결 행부터 잠근다.
        Battle battle = repository.lock(battleId).orElse(null);
        if (battle == null) {
            log.warn("Submission {} points to battle {}, which does not exist; ignoring its result",
                    submission.id(), battleId);
            return;
        }
        notifier.toUser(submission.userId(), new SubmissionResult(battleId, submission.id(), submission.verdict(),
                submission.failedCase(), submission.timeMs(), submission.message()));
        notifier.toBattle(new OpponentSubmitted(battleId, submission.userId(), submission.id(),
                submission.submittedAt(), SubmissionStatus.DONE, submission.verdict()));
        if (!battle.status().isRunning()) {
            // 기권 등으로 이미 끝난 대결이다. 결과는 낸 사람에게 알리지만, 끝난 대결의 성적과 승자는 바꾸지 않는다.
            log.info("Battle {} is already {}; submission {} ({}) does not change it",
                    battleId, battle.status(), submission.id(), submission.verdict());
            return;
        }
        review(battle, clock.now());
    }

    /**
     * 두 사람의 성적을 제출에서 다시 매겨 바뀐 값만 저장하고, 종료 조건을 확인한다. 대결 행을 잠근 트랜잭션 안에서만
     * 부른다. battle은 잠근 뒤에 읽은 값이어야 한다.
     *
     * <p>이 클래스는 트랜잭션 프록시를 거쳐 불리므로(@Transactional이 있다), 다른 클래스(BattleService)가 부르는 메서드는
     * public으로 둔다. 패키지 안에서만 보이는 메서드는 프록시가 가로채지 못하는 경우가 있어, 그러면 필드가 비어 있는 프록시
     * 객체에서 그대로 실행된다.
     */
    public void review(Battle battle, Instant now) {
        List<Participant> participants = repository.findParticipants(battle.id());
        if (participants.size() != 2 || battle.startsAt() == null || battle.endsAt() == null) {
            // 둘 다 준비해야 시작하므로 시작한 대결에는 늘 두 사람과 시작·종료 시각이 있다. 없으면 데이터가 잘못된 것이다.
            log.warn("Battle {} is {} but has {} participant(s) and startsAt={}; not reviewing it",
                    battle.id(), battle.status(), participants.size(), battle.startsAt());
            return;
        }
        Map<Long, List<BattleSubmission>> submissionsByUser = repository.findSubmissions(battle.id()).stream()
                .collect(Collectors.groupingBy(BattleSubmission::userId));
        List<FinishRules.Standing> standings = new ArrayList<>(2);
        for (Participant participant : participants) {
            List<BattleSubmission> submissions = submissionsByUser.getOrDefault(participant.userId(), List.of());
            standings.add(rescore(battle, participant, submissions, now));
        }

        FinishRules.Decision decision =
                FinishRules.decide(battle.status(), battle.endsAt(), now, standings.get(0), standings.get(1));
        switch (decision) {
            case FinishRules.Finish finish -> finish(battle, finish.reason(), finish.winnerUserId(), now);
            case FinishRules.Continue next -> {
                if (next.timeUp() && repository.startFinishing(battle.id()) == 1) {
                    log.info("Battle {} is out of time; waiting for the submissions still being judged", battle.id());
                }
            }
        }
    }

    /** 한 사람의 성적을 다시 매긴다. 맞히지 못한 사람이면 바뀐 값을 저장한다. */
    private FinishRules.Standing rescore(
            Battle battle, Participant participant, List<BattleSubmission> submissions, Instant now) {
        BattleScoring.Outcome evaluated = scoring.evaluate(submissions);
        BattleScoring.Outcome outcome;
        Long score;
        if (participant.solved()) {
            // 한 번 맞힌 성적은 바꾸지 않는다. 그 정답 제출 앞의 제출은 모두 채점이 끝나 바뀌지 않고, 뒤에 낸 제출은 세지
            // 않기 때문이다. 채점 중인 제출이 남았는지만 새로 본다(시간이 끝나면 그것까지 기다린다).
            outcome = new BattleScoring.Outcome(participant.wrongCount(), participant.solvedSubmissionId(),
                    participant.solvedAt(), evaluated.pending());
            score = participant.scoreSeconds() == null ? null : participant.scoreSeconds().longValue();
        } else {
            outcome = evaluated;
            score = outcome.solved() ? scoring.score(battle.startsAt(), outcome, participant.hints()) : null;
            if (outcome.solved() || outcome.wrongCount() != participant.wrongCount()) {
                repository.updateOutcome(battle.id(), participant.userId(), outcome.wrongCount(), outcome.solvedAt(),
                        outcome.solvedSubmissionId(), score == null ? null : Math.toIntExact(score));
            }
        }
        long bestPossible = scoring.bestPossibleScore(battle.startsAt(), now, outcome.wrongCount(), participant.hints());
        return new FinishRules.Standing(participant.userId(), outcome, score, bestPossible);
    }

    /**
     * 진행 중인 대결을 끝낸다. 조건부 UPDATE가 1행을 바꿨을 때만 종료 소식을 걸어 두고 true를 돌려준다. 이미 끝난 대결이면
     * 아무것도 하지 않고 false다.
     *
     * @param winnerUserId 이긴 사람. 무승부면 null
     */
    public boolean finish(Battle battle, FinishReason reason, @Nullable Long winnerUserId, Instant now) {
        if (repository.finish(battle.id(), winnerUserId, reason, now) != 1) {
            log.info("Battle {} was already over; not finishing it again as {}", battle.id(), reason);
            return false;
        }
        notifier.toBattle(new BattleFinished(
                battle.id(), BattleStatus.FINISHED, winnerUserId, reason, participantViews(battle.id())));
        log.info("Battle {} finished: {}, winner {}", battle.id(), reason, winnerUserId == null ? "none" : winnerUserId);
        return true;
    }

    /** 시작하기 전의 대결을 닫는다. 조건부 UPDATE가 1행을 바꿨을 때만 소식을 걸어 두고 true를 돌려준다. */
    public boolean cancel(Battle battle, Instant now) {
        if (repository.cancel(battle.id(), now) != 1) {
            return false;
        }
        notifier.toBattle(new BattleFinished(
                battle.id(), BattleStatus.CANCELLED, null, FinishReason.CANCELLED, participantViews(battle.id())));
        log.info("Battle {} was cancelled before it started", battle.id());
        return true;
    }

    private List<ParticipantView> participantViews(long battleId) {
        return repository.findParticipants(battleId).stream().map(ParticipantView::from).toList();
    }
}
