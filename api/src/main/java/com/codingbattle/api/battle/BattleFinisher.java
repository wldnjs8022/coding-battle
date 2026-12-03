package com.codingbattle.api.battle;

import com.codingbattle.api.battle.BattleMessage.BattleFinished;
import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 진행 중인 대결을 끝내는 임계 구역을 지키는 방법 하나({@link FinishStrategy}). 대결을 읽고, 두 사람의 성적을 다시 매기고, 끝낼지
 * 정하고(판정, {@link Ruling}), 성적과 상태를 쓴다. 세 방법(비관적 락, 조건부 UPDATE, 낙관적 락)은 이 판정과 쓰기를 똑같이 하고,
 * 판정 앞에서 대결 행을 어떻게 얻고 쓸 때 무엇을 확인하는지만 다르다. 테스트에만 있는 순진한 방법도 이 클래스를 이어받는다.
 *
 * <p>심판({@link BattleReferee})이 지금 고른 방법({@link BattleFinishers})으로 네 곳을 부른다.
 * <ul>
 *   <li>채점 결과가 처음 반영될 때: 결과를 쓴 트랜잭션(JudgeResultService, READ COMMITTED) 안에서 {@link #load},
 *       {@link #reviewResult}.</li>
 *   <li>1초마다 도는 스케줄러: 대결마다 새 트랜잭션(READ COMMITTED)에서 {@link #load}, {@link #review}.</li>
 *   <li>힌트를 연 뒤: 힌트를 적은 트랜잭션 안에서 {@link #load}, {@link #review}. 힌트를 적는 일은 대결 행을 먼저 잠그므로,
 *       어느 방법이든 잠금을 쥔 채 확인한다.</li>
 *   <li>기권: 기권 요청의 트랜잭션 안에서 {@link #forfeit}.</li>
 * </ul>
 *
 * <p>어느 방법이든 지키는 것:
 * <ul>
 *   <li>끝내기와 FINISHING으로 바꾸기는 3단계의 조건부 UPDATE로 한다. 1행을 바꾼 쪽만 종료 소식을 건다.</li>
 *   <li>성적이든 상태든 무엇을 쓰려면 먼저 대결 행을 쥔다(잠그거나, 조건부 UPDATE나 버전 비교로 잡는다). 제출과 힌트는 대결
 *       행을 잠근 뒤 "이미 맞혔는지"를 보므로, 성적(맞힘)을 적는 일도 같은 행으로 줄을 서야 한다. 또 행을 쥘 때 진행 중인지
 *       확인하므로 끝난 대결의 성적을 고치지 않는다.</li>
 *   <li>채점 결과의 트랜잭션은 쓸 것이 없어 보여도 커밋하기 전에 대결 행을 쥔다({@link #reviewResult}). 1초마다 도는 확인과
 *       힌트를 연 뒤의 확인은 쓸 것이 없으면 아무것도 쥐지 않는다({@link #review}의 설명).</li>
 *   <li>잠금 순서는 3단계처럼 대결 행, 그다음 참가자 행이다. 두 트랜잭션이 서로 거꾸로 잡고 기다리다 멈추지(데드락) 않게
 *       한다.</li>
 *   <li>소식은 마지막에 정한 상태로만, 커밋된 뒤에 보낸다({@link BattleNotifier}).</li>
 * </ul>
 */
abstract class BattleFinisher {

    // 로그는 3단계처럼 심판의 이름으로 남긴다. 방법을 바꿔도 api 로그에 찍히는 줄이 같다.
    static final Logger log = LoggerFactory.getLogger(BattleReferee.class);

    final BattleRepository repository;
    final BattleNotifier notifier;
    final BattleClock clock;
    final BattleScoring scoring;
    final FinishStats stats;

    BattleFinisher(BattleRepository repository, BattleNotifier notifier, BattleClock clock, BattleProperties properties,
            FinishStats stats) {
        this.repository = repository;
        this.notifier = notifier;
        this.clock = clock;
        this.scoring = BattleScoring.of(properties);
        this.stats = stats;
    }

    /** 로그와 실험 결과에 쓰는 이름. */
    abstract String name();

    /**
     * 채점 결과와 스케줄러가 대결을 처음 읽는 법. 비관적 락은 잠그고 읽고, 나머지 방법은 잠그지 않고 읽는다. 대결이 없으면 빈
     * 값이다.
     */
    abstract Optional<Battle> load(long battleId);

    /**
     * 진행 중인 대결 하나를 확인한다. 성적을 다시 매겨 바뀐 값을 적고, 종료 조건({@link FinishRules})이 맞으면 끝내거나
     * FINISHING으로 바꾼다. 지금 트랜잭션(READ COMMITTED) 안에서 부른다. 같은 충돌로 매번 실패하는 예외는 던지지 않는다. 채점
     * 결과의 트랜잭션에서 예외를 던지면 결과까지 롤백되고 같은 메시지가 다시 배달되기 때문이다(2단계에서 배운 것).
     *
     * <p>1초마다 도는 확인과 힌트를 연 뒤의 확인이 부른다. 조건부 UPDATE와 낙관적 락은 바꿀 것이 없으면 아무것도 쓰지 않고
     * 잠그지도 않는다. 확인은 그래도 된다.
     * <ul>
     *   <li>확인은 판단의 입력(제출, 채점 결과, 힌트, 기권)을 하나도 바꾸지 않는다. 아무것도 쓰지 않은 확인은 아무것도 바꾸지 않은
     *       채 커밋된다.</li>
     *   <li>입력을 바꾸는 쪽은 모두 대결 행을 쥔 채 커밋한다. 제출과 힌트는 먼저 잠그고, 채점 결과는 {@link #reviewResult}로 쥐고,
     *       기권은 끝내기 UPDATE로 잡는다. 그래서 입력을 마지막으로 바꾼 트랜잭션은 행을 쥔 뒤 그때까지 커밋된 것을 모두 보고,
     *       그 입력으로 끝낼 때가 되면 스스로 끝낸다(새 제출은 끝낼 때를 만들지 않고 미루기만 한다. 힌트는 그 트랜잭션 안에서 이
     *       메서드를 부른다).</li>
     *   <li>확인이 낡은 값을 읽었다면 아직 커밋되지 않은 입력이 있었다는 뜻이고, 그 입력의 트랜잭션이 대신 정한다. 확인만의 몫은
     *       시간이 흘러서만 맞는 조건(시간 종료, 따라잡을 수 없음)과 낙관적 락의 채점 결과가 시도를 다 써서 그만두고 남긴 것인데,
     *       이번에 놓쳐도 다음 확인(최대 1초 뒤)이 본다.</li>
     *   <li>확인이 쓸 때(끝내기, FINISHING)는 조건부 UPDATE로 잡고 다시 읽어 확인하거나 version을 비교하므로 낡은 판정을 쓰지
     *       않는다.</li>
     * </ul>
     * 그래서 확인의 낡은 읽기는 종료를 늦출 수는 있어도 틀리게 만들지는 않는다.
     *
     * @param battle {@link #load}로 읽은 진행 중(IN_PROGRESS, FINISHING)인 대결
     * @param now    지금 시각
     */
    abstract void review(Battle battle, Instant now);

    /**
     * 채점 결과의 트랜잭션에서 부르는 확인. 판정과 쓰기는 {@link #review}와 같은데, 바꿀 것이 없다는 판정이 나와도 커밋하기 전에
     * 대결 행을 쥔다. 비관적 락은 처음부터 잠그고 읽으므로 {@link #review} 그대로다. 조건부 UPDATE는 그래도
     * {@link BattleRepository#touch}로 잡고 잡은 뒤 다시 읽어 확인하고, 낙관적 락은 그래도 version을 비교해 쓴다.
     *
     * <p>왜 쥐어야 하나. 쓰기 치우침(write skew) 때문이다. 방장이 10초에 낸 제출(WA)과 20초에 낸 제출(AC)의 결과가 거의 같은
     * 때 반영된다고 하자. 두 트랜잭션은 저마다 제 제출을 DONE으로 썼고 아직 커밋하지 않았다. READ COMMITTED라 서로 상대의 제출을
     * 아직 채점 중으로 본다. WA 쪽은 틀린 수 1을 적으려고 행을 쥔다. AC 쪽은 앞의 제출이 채점 중이라 점수를 셀 수 없으니
     * (BattleScoring#evaluate가 그 제출에서 멈춘다) "바꿀 것이 없다"로 정한다. 여기서 행을 쥐지 않으면 둘은 같은 행으로 줄을
     * 서지 않고 둘 다 커밋한다. 두 제출은 DONE인데 적힌 성적은 "틀린 1, 못 맞힘"이다. 상대가 이미 맞혔다면 BOTH_SOLVED로 끝났어야
     * 하는데 다음 확인까지 진행 중으로 남고, 그 틈에 상대가 기권하면 그 낡은 성적으로 기권이 받아들여져 굳는다. 두 결과가 다
     * 커밋된 뒤에 온 기권인데도 그렇다. 시간이 끝나 FINISHING에서 마지막 두 결과(방장의 CE, 상대의 WA)가 같이 와도 같다. CE는
     * 벌점이 없어 바꿀 것이 없으니 행을 쥐지 않고, 둘 다 상대를 채점 중으로 본 채 커밋해 다음 확인까지 끝나지 않는다. 저마다 읽은
     * 것에 비춰 보면 맞는 쓰기인데 둘을 합치면 틀린다.
     *
     * <p>고치는 법은 충돌을 대결 행 위에 드러내는 것이다. 두 결과가 모두 행을 쥐면 뒤의 것이 앞의 것의 커밋을 기다리고, 그 뒤에
     * 다시 읽어(조건부 UPDATE는 잡은 뒤의 확인, 낙관적 락은 version 충돌 뒤의 다시 읽기) 둘 다 보고 정한다. 대가는 채점 결과마다
     * 대결 행의 잠금 하나다. 확인({@link #review})까지 그럴 필요는 없다(그 설명).
     */
    void reviewResult(Battle battle, Instant now) {
        review(battle, now);
    }

    /**
     * 기권. 진행 중(카운트다운 포함)이고 종료 시각 전이면 대결을 끝내고 상대가 이긴다(FORFEIT). 판단에 쓴 시각을 돌려준다. 받을
     * 수 없으면 그 이유의 {@link ApiException}을 던진다(규칙은 BattleService#forfeit). 지금 트랜잭션(READ COMMITTED) 안에서
     * 부른다. 그 예외가 {@link FinishedBeforeForfeitException}이면 이 트랜잭션이 쓴 끝내기는 커밋된다(낙관적 락).
     */
    abstract Instant forfeit(long battleId, long userId);

    /**
     * 대결을 읽은 값으로 판정한다. 참가자와 제출을 읽고(READ COMMITTED라 문장마다 그때까지 커밋된 것을 본다) 두 사람의 성적을
     * 다시 매긴다. 아직 아무것도 쓰지 않는다.
     *
     * @param battle 판정할 대결. 상태는 IN_PROGRESS나 FINISHING이다
     */
    Ruling rule(Battle battle, Instant now) {
        List<Participant> participants = repository.findParticipants(battle.id());
        if (participants.size() != 2 || battle.startsAt() == null || battle.endsAt() == null) {
            // 둘 다 준비해야 시작하므로 시작한 대결에는 늘 두 사람과 시작·종료 시각이 있다. 없으면 데이터가 잘못된 것이다.
            log.warn("Battle {} is {} but has {} participant(s) and startsAt={}; not reviewing it",
                    battle.id(), battle.status(), participants.size(), battle.startsAt());
            return new Ruling(battle, now, List.of(), FinishRules.Decision.KEEP_GOING);
        }
        Map<Long, List<BattleSubmission>> submissionsByUser = repository.findSubmissions(battle.id()).stream()
                .collect(Collectors.groupingBy(BattleSubmission::userId));
        List<FinishRules.Standing> standings = new ArrayList<>(2);
        List<OutcomeUpdate> updates = new ArrayList<>(2);
        for (Participant participant : participants) {
            List<BattleSubmission> submissions = submissionsByUser.getOrDefault(participant.userId(), List.of());
            standings.add(rescore(battle, participant, submissions, now, updates));
        }
        FinishRules.Decision decision =
                FinishRules.decide(battle.status(), battle.endsAt(), now, standings.get(0), standings.get(1));
        return new Ruling(battle, now, List.copyOf(updates), decision);
    }

    /** 한 사람의 성적을 다시 매긴다. 맞히지 못한 사람의 성적이 바뀌었으면 updates에 더한다. */
    private FinishRules.Standing rescore(Battle battle, Participant participant, List<BattleSubmission> submissions,
            Instant now, List<OutcomeUpdate> updates) {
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
                updates.add(new OutcomeUpdate(participant.userId(), outcome.wrongCount(), outcome.solvedAt(),
                        outcome.solvedSubmissionId(), score == null ? null : Math.toIntExact(score)));
            }
        }
        long bestPossible = scoring.bestPossibleScore(battle.startsAt(), now, outcome.wrongCount(), participant.hints());
        return new FinishRules.Standing(participant.userId(), outcome, score, bestPossible);
    }

    /** 판정의 성적을 적는다. 대결 행을 쥔 뒤에만 부른다. */
    void record(Ruling ruling) {
        for (OutcomeUpdate update : ruling.updates()) {
            repository.updateOutcome(ruling.battle().id(), update.userId(), update.wrongCount(), update.solvedAt(),
                    update.solvedSubmissionId(), update.scoreSeconds());
        }
    }

    /**
     * 대결 행을 쥐고 있을 때(잠갔거나 조건부 UPDATE로 잡았을 때) 판정대로 쓴다. 3단계의 순서 그대로다. 성적을 적고, 끝내거나
     * FINISHING으로 바꾼다. 상태를 바꾸는 UPDATE는 version도 올린다. 성적만 적었다면 버전 규칙대로 version을 따로 올린다.
     *
     * @param versionBumped 이 트랜잭션이 대결 행을 잡으면서 이미 version을 올렸는지
     */
    void applyHeld(Ruling ruling, boolean versionBumped) {
        record(ruling);
        long battleId = ruling.battle().id();
        FinishRules.Finish finish = ruling.finish();
        if (finish != null) {
            finishHeld(battleId, finish.reason(), finish.winnerUserId(), ruling.now());
        } else if (ruling.startsFinishing()) {
            if (repository.startFinishing(battleId) == 1) {
                logOutOfTime(battleId);
            }
        } else if (!ruling.updates().isEmpty() && !versionBumped) {
            repository.bumpVersion(battleId);
        }
    }

    /**
     * 대결 행을 쥔 채 끝낸다. 조건부 UPDATE가 1행을 바꿨을 때만 종료 소식을 걸어 두고 true를 돌려준다. 이미 끝난 대결이면
     * 아무것도 하지 않고 false다.
     *
     * @param winnerUserId 이긴 사람. 무승부면 null
     */
    boolean finishHeld(long battleId, FinishReason reason, @Nullable Long winnerUserId, Instant now) {
        if (repository.finish(battleId, winnerUserId, reason, now) != 1) {
            log.info("Battle {} was already over; not finishing it again as {}", battleId, reason);
            return false;
        }
        announceFinished(battleId, reason, winnerUserId);
        return true;
    }

    /** 이 트랜잭션이 FINISHED로 바꾼 대결의 종료 소식을 걸어 둔다. 두 사람의 마지막 성적은 지금(쓴 뒤에) 읽는다. */
    void announceFinished(long battleId, FinishReason reason, @Nullable Long winnerUserId) {
        List<ParticipantView> participants =
                repository.findParticipants(battleId).stream().map(ParticipantView::from).toList();
        notifier.toBattle(new BattleFinished(battleId, BattleStatus.FINISHED, winnerUserId, reason, participants));
        log.info("Battle {} finished: {}, winner {}", battleId, reason, winnerUserId == null ? "none" : winnerUserId);
    }

    void logOutOfTime(long battleId) {
        log.info("Battle {} is out of time; waiting for the submissions still being judged", battleId);
    }

    void logCorrection(long battleId, String claimed, String corrected) {
        log.info("Battle {} was claimed as {} but confirmed as {}; corrected it before committing",
                battleId, claimed, corrected);
    }

    /**
     * 대결의 참가자들. userId가 참가자가 아니면 404(BATTLE_NOT_FOUND)다. 참가자가 아닌 사람에게는 대결이 있는지도 알리지 않는다.
     */
    List<Participant> participantsOf(long battleId, long userId) {
        List<Participant> participants = repository.findParticipants(battleId);
        if (participants.stream().noneMatch(participant -> participant.userId() == userId)) {
            throw battleNotFound();
        }
        return participants;
    }

    /**
     * 기권을 받을 수 있으면 이길 사람(상대)을 돌려주고, 아니면 그 이유의 ApiException을 던진다. 3단계의 규칙 그대로다. 시작 전이면
     * BATTLE_NOT_STARTED, 종료 시각부터와 FINISHING, FINISHED, CANCELLED는 BATTLE_OVER다.
     */
    static @Nullable Long forfeitWinner(Battle battle, List<Participant> participants, long userId, Instant now) {
        return switch (battle.status()) {
            case WAITING -> throw new ApiException(ErrorCode.BATTLE_NOT_STARTED);
            case IN_PROGRESS -> {
                if (!now.isBefore(Objects.requireNonNull(battle.endsAt()))) {
                    throw new ApiException(ErrorCode.BATTLE_OVER);
                }
                yield participants.stream()
                        .map(Participant::userId)
                        .filter(id -> id != userId)
                        .findFirst()
                        .orElse(null);
            }
            case FINISHING, FINISHED, CANCELLED -> throw new ApiException(ErrorCode.BATTLE_OVER);
        };
    }

    static ApiException battleNotFound() {
        return new ApiException(ErrorCode.BATTLE_NOT_FOUND);
    }

    /**
     * 고쳐 적을 성적 한 사람분. battle_participants의 열과 같다.
     *
     * @param solvedAt           점수에 들어간 정답 제출의 제출 시각. 못 맞혔으면 null
     * @param solvedSubmissionId 그 정답 제출. 못 맞혔으면 null
     * @param scoreSeconds       점수(초). 못 맞혔으면 null
     */
    record OutcomeUpdate(
            long userId, int wrongCount, @Nullable Instant solvedAt, @Nullable Long solvedSubmissionId,
            @Nullable Integer scoreSeconds) {
    }

    /**
     * 대결 하나를 한 시점에 읽고 내린 판정. 무엇을 쓸지만 정했고 아직 아무것도 쓰지 않았다.
     *
     * @param battle   판정할 때 본 대결 행(상태와 version도 그때의 값)
     * @param now      판정한 시각
     * @param updates  고쳐 적을 성적. 바뀐 사람만 들어 있다
     * @param decision 끝낼지, 기다릴지({@link FinishRules})
     */
    record Ruling(Battle battle, Instant now, List<OutcomeUpdate> updates, FinishRules.Decision decision) {

        /** 끝낸다면 그 판정. 아니면 null. */
        FinishRules.@Nullable Finish finish() {
            return decision instanceof FinishRules.Finish finish ? finish : null;
        }

        /** 시간이 끝났고 채점 중인 제출이 있는데 대결이 아직 IN_PROGRESS라서 FINISHING으로 바꿔야 하는지. */
        boolean startsFinishing() {
            return decision instanceof FinishRules.Continue next && next.timeUp()
                    && battle.status() == BattleStatus.IN_PROGRESS;
        }

        /** 대결 행도 성적도 바꾸지 않는지. 이때는 아무것도 쓰지 않는다. */
        boolean changesNothing() {
            return updates.isEmpty() && finish() == null && !startsFinishing();
        }

        /** 로그에 남기는 짧은 이름(예: FINISH TIME_UP winner 3, FINISHING, KEEP). */
        String describe() {
            FinishRules.Finish finish = finish();
            if (finish != null) {
                return "FINISH " + finish.reason() + " winner " + (finish.winnerUserId() == null ? "none" : finish.winnerUserId());
            }
            return startsFinishing() ? "FINISHING" : "KEEP";
        }
    }
}
