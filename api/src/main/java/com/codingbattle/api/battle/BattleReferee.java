package com.codingbattle.api.battle;

import com.codingbattle.api.battle.BattleMessage.BattleFinished;
import com.codingbattle.api.battle.BattleMessage.OpponentSubmitted;
import com.codingbattle.api.battle.BattleMessage.SubmissionResult;
import com.codingbattle.api.battle.BattleRepository.JudgedSubmission;
import com.codingbattle.api.submission.SubmissionJudgedEvent;
import com.codingbattle.api.submission.SubmissionStatus;
import java.time.Instant;
import java.util.List;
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
 * <p>네 곳에서 부른다.
 * <ul>
 *   <li>채점 결과가 처음 반영될 때({@link #onSubmissionJudged}). 둘 다 맞혔으면 스케줄러를 기다리지 않고 바로 끝낸다.</li>
 *   <li>1초마다 도는 스케줄러(BattleTicker → {@link #checkInNewTransaction}). 시간이 흘러서만 맞는 조건(시간 종료,
 *       상대가 이제 더는 이길 수 없음)은 아무 요청이 없어도 여기서 잡힌다.</li>
 *   <li>힌트를 연 뒤(BattleService → {@link #reviewAfterHint}). 힌트 벌점으로 상대의 조기 종료 조건이 바로 맞을 수 있다.</li>
 *   <li>기권(BattleService → {@link #forfeit}).</li>
 * </ul>
 *
 * <p>대결을 읽고 정하고 쓰는 일(임계 구역)은 지금 고른 끝내기 방법({@link BattleFinishers}, app.battle.finish-strategy)이 한다.
 * 기본값인 비관적 락은 3단계 그대로 대결 행을 먼저 잠근다. 어느 방법이든 끝내는 일은 상태를 조건으로 건 UPDATE
 * ({@link BattleRepository#finish}. 조건부 UPDATE 방법은 읽은 상태로만 잡는 {@link BattleRepository#finishFrom})로 하고 1행을
 * 바꾼 트랜잭션만 종료 소식을 보낸다. 기권과 동시에 맞힘처럼 여러 곳이 한꺼번에 끝내려 해도 이 UPDATE가 두 번째부터는 0행을
 * 바꾸므로, 종료 소식은 한 번만 나가고 승자도 하나로 정해진다.
 *
 * <p>이 클래스는 트랜잭션 프록시를 거쳐 불리므로(@Transactional이 있다), 다른 클래스(BattleService, BattleTicker)가 부르는
 * 메서드는 public으로 둔다. 패키지 안에서만 보이는 메서드는 프록시가 가로채지 못하는 경우가 있어, 그러면 필드가 비어 있는
 * 프록시 객체에서 그대로 실행된다.
 */
@Component
public class BattleReferee {

    private static final Logger log = LoggerFactory.getLogger(BattleReferee.class);

    private final BattleRepository repository;
    private final BattleNotifier notifier;
    private final BattleClock clock;
    private final BattleFinishers finishers;
    private final TransactionTemplate readCommitted;

    public BattleReferee(BattleRepository repository, BattleNotifier notifier, BattleClock clock,
            BattleFinishers finishers, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.notifier = notifier;
        this.clock = clock;
        this.finishers = finishers;
        this.readCommitted = new TransactionTemplate(transactionManager);
        this.readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /**
     * 대결 하나를 자기 트랜잭션에서 확인한다. 스케줄러가 대결마다 부른다. 대결마다 트랜잭션을 나누어서, 한 대결이 실패하거나
     * 잠금을 기다려도 다른 대결의 확인이 함께 롤백되거나 오래 묶이지 않게 한다.
     */
    public void checkInNewTransaction(long battleId) {
        readCommitted.executeWithoutResult(status -> {
            BattleFinisher finisher = finishers.current();
            Battle battle = finisher.load(battleId).orElse(null);
            // 목록을 읽은 뒤 확인하기 전에 다른 트랜잭션이 끝냈을 수 있다. 지금 읽은 상태를 본다. 시각은 대결을 읽은(비관적
            // 락이면 잠근) 뒤에 읽는다.
            if (battle != null && battle.status().isRunning()) {
                finisher.review(battle, clock.now());
            }
        });
    }

    /**
     * 채점 결과가 처음 반영됐다. 결과를 쓴 트랜잭션(JudgeResultService) 안에서 불리므로 결과와 이 일은 함께 커밋되거나 함께
     * 롤백된다(MANDATORY: 트랜잭션 밖에서 불리면 예외).
     *
     * <p>예상할 수 있는 경우(연습 제출, 이미 끝난 대결, 끝내기 방법의 충돌)에는 예외를 던지지 않고 돌아간다. 여기서 예외를
     * 던지면 결과도 롤백되고 judge.result의 메시지가 다시 배달되는데, 같은 이유로 매번 실패하면 열한 번째 실패에서
     * judge.result.dlq로 간다. 그러면 그 제출은 api를 다시 켤 때까지 채점 중으로 남는다(2단계에서 배운 것). DB에 쓰지 못하는 것
     * 같은 진짜 장애만 예외로 올려 보내 다시 배달되게 한다.
     */
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void onSubmissionJudged(SubmissionJudgedEvent event) {
        // 이 트랜잭션이 방금 결과를 쓴 제출 행이다. 어느 대결의 제출인지 알아야 그 대결을 읽을 수 있어서 이것만 먼저 읽는다.
        JudgedSubmission submission = repository.findJudgedSubmission(event.submissionId()).orElse(null);
        if (submission == null || submission.battleId() == null) {
            return; // 연습 제출
        }
        long battleId = submission.battleId();
        BattleFinisher finisher = finishers.current();
        // 대결의 다른 것(참가자, 다른 제출)을 읽기 전에 대결을 읽는다. 비관적 락이면 여기서 잠근다.
        Battle battle = finisher.load(battleId).orElse(null);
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
        // 채점 결과는 바꿀 것이 없어 보여도 커밋하기 전에 대결 행을 쥔다. 같은 대결의 결과 둘이 같은 때 와도 뒤의 것이 둘 다 보고
        // 정하게 하려는 것이다(BattleFinisher#reviewResult).
        finisher.reviewResult(battle, clock.now());
    }

    /**
     * 힌트를 연 트랜잭션 안에서 대결을 다시 확인한다. 벌점이 늘어 연 사람이 받을 수 있는 가장 좋은 점수가 올랐으니, 상대가 이미
     * 맞혔다면 조기 종료(OPPONENT_CANNOT_WIN) 조건이 지금 맞을 수 있다. 힌트를 적은 트랜잭션은 대결 행을 이미 잠갔으므로 어느
     * 방법이든 잠금을 쥔 채 확인한다. 다시 읽으면 방금 적은 힌트와 올린 version이 보인다. AI 힌트를 적는 트랜잭션
     * (BattleService#recordAiHint)도 같은 까닭으로 부른다.
     */
    public void reviewAfterHint(long battleId, Instant now) {
        BattleFinisher finisher = finishers.current();
        Battle battle = finisher.load(battleId).orElse(null);
        if (battle != null && battle.status().isRunning()) {
            finisher.review(battle, now);
        }
    }

    /**
     * 기권. 지금 고른 방법으로 대결을 끝내고, 판단에 쓴 시각을 돌려준다. 받을 수 없으면 그 이유의 ApiException을 던진다(규칙은
     * BattleService#forfeit). 기권 요청의 트랜잭션(READ COMMITTED) 안에서 부른다.
     *
     * <p>이 메서드에는 @Transactional을 붙이지 않는다. 낙관적 락의 기권은 규칙이 이미 끝내는 대결을 끝내고
     * FinishedBeforeForfeitException을 던지는데, 붙이면 이 메서드의 트랜잭션 프록시가 그 예외를 보고 트랜잭션을 롤백만 하게
     * 표시한다. 그러면 BattleService#forfeit가 커밋하려 해도 그 끝내기가 롤백된다.
     */
    public Instant forfeit(long battleId, long userId) {
        return finishers.current().forfeit(battleId, userId);
    }

    /**
     * 시작하기 전의 대결을 닫는다. 대결 행을 잠근 트랜잭션(나가기) 안에서 부른다. 조건부 UPDATE가 1행을 바꿨을 때만 소식을 걸어
     * 두고 true를 돌려준다.
     */
    public boolean cancel(Battle battle, Instant now) {
        if (repository.cancel(battle.id(), now) != 1) {
            return false;
        }
        List<ParticipantView> participants =
                repository.findParticipants(battle.id()).stream().map(ParticipantView::from).toList();
        notifier.toBattle(new BattleFinished(battle.id(), BattleStatus.CANCELLED, null, FinishReason.CANCELLED, participants));
        log.info("Battle {} was cancelled before it started", battle.id());
        return true;
    }
}
