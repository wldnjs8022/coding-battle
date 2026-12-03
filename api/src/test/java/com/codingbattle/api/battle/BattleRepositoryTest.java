package com.codingbattle.api.battle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.problem.ProblemRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 대결 SQL이 약속한 것을 진짜 MySQL로 확인한다. 초대 코드가 겹쳐도 같은 트랜잭션 안에서 다시 넣을 수 있는지, 상태를 바꾸는
 * UPDATE가 기대한 상태에서만 1행을 바꾸는지(두 번 시작하거나 두 번 끝나지 않는지), 대결 행을 바꾸는 문장이 모두 version을
 * 올리고 낙관적 락의 쓰기가 version을 비교하는지, 조건부 UPDATE의 끝내기 잡기가 읽은 상태에서만 끝내는지(4단계).
 */
@IntegrationTest
class BattleRepositoryTest {

    @Autowired
    BattleRepository repository;

    @Autowired
    ProblemRepository problemRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    PlatformTransactionManager transactionManager;

    private long problemId;

    @BeforeEach
    void setUp() {
        problemId = problemRepository.findBySlug("sum-two").orElseThrow().getId();
    }

    @Test
    void aTakenInviteCodeIsReplacedWithinTheSameTransaction() {
        // 같은 씨앗의 난수는 같은 코드를 차례로 낸다. 첫 코드의 방을 먼저 만들어 두면 다음 시도의 첫 코드가 겹친다.
        String taken = new InviteCodes(new Random(20261202)).next();
        if (count("SELECT COUNT(*) FROM battles WHERE invite_code = ?", taken) == 0) {
            inTransaction(() -> repository.insert(taken, problemId, Instant.now()));
        }
        List<String> tried = new ArrayList<>();

        long battleId = inTransaction(() -> new InviteCodes(new Random(20261202)).insertUnique(code -> {
            tried.add(code);
            return repository.insert(code, problemId, Instant.now());
        }));

        // 첫 INSERT는 UNIQUE 키에 걸렸지만(MySQL은 그 문장만 되돌린다), 같은 트랜잭션에서 넣은 둘째 코드의 행은 커밋됐다.
        assertThat(tried).hasSize(2).first().isEqualTo(taken);
        assertThat(jdbcTemplate.queryForObject("SELECT invite_code FROM battles WHERE id = ?", String.class, battleId))
                .isEqualTo(tried.get(1));
    }

    @Test
    void statusChangesOnlyFromTheExpectedStatus() {
        Instant now = Instant.parse("2026-12-02T10:00:00Z");
        long battleId = inTransaction(() -> new InviteCodes().insertUnique(code -> repository.insert(code, problemId, now)));

        // 한 트랜잭션에서 대결 행을 잠근 채 차례로 바꿔 본다. 1초마다 도는 스케줄러가 그사이 이 대결을 건드리지 못한다.
        inTransaction(() -> {
            repository.lock(battleId).orElseThrow();
            // WAITING: 시작 전이라 FINISHING이나 FINISHED로 가지 않는다.
            assertThat(repository.startFinishing(battleId)).isZero();
            assertThat(repository.finish(battleId, null, FinishReason.TIME_UP, now)).isZero();
            // 시작은 한 번뿐이다. 시작한 대결은 닫을(CANCELLED) 수 없다.
            assertThat(repository.start(battleId, now.plusSeconds(5), now.plusSeconds(1805))).isOne();
            assertThat(repository.start(battleId, now.plusSeconds(9), now.plusSeconds(1809))).isZero();
            assertThat(repository.cancel(battleId, now)).isZero();
            // IN_PROGRESS → FINISHING도 한 번뿐이다.
            assertThat(repository.startFinishing(battleId)).isOne();
            assertThat(repository.startFinishing(battleId)).isZero();
            // FINISHING에서 끝낼 수 있고, 끝난 대결은 다시 끝나지 않는다. 두 번째 이유(FORFEIT)는 적히지 않는다.
            assertThat(repository.finish(battleId, null, FinishReason.TIME_UP, now.plusSeconds(1806))).isOne();
            assertThat(repository.finish(battleId, null, FinishReason.FORFEIT, now.plusSeconds(1807))).isZero();
            return null;
        });

        Battle finished = repository.find(battleId).orElseThrow();
        assertThat(finished.status()).isEqualTo(BattleStatus.FINISHED);
        assertThat(finished.finishReason()).isEqualTo(FinishReason.TIME_UP);
        assertThat(finished.startsAt()).isEqualTo(now.plusSeconds(5));
        assertThat(finished.finishedAt()).isEqualTo(now.plusSeconds(1806));
        assertThat(finished.winnerUserId()).isNull();
    }

    /**
     * 버전 규칙(V6): 대결 행을 바꾸는 문장은 모두 version을 1 올린다. 낙관적 락의 쓰기는 version이 읽은 값 그대로일 때만 바꾸고,
     * 3단계의 상태 조건도 그대로 본다.
     */
    @Test
    void everyWriteToABattleBumpsItsVersionAndOptimisticWritesCompareIt() {
        Instant now = Instant.parse("2026-12-03T10:00:00Z");
        long battleId = inTransaction(() -> new InviteCodes().insertUnique(code -> repository.insert(code, problemId, now)));
        long cancelled = inTransaction(() -> new InviteCodes().insertUnique(code -> repository.insert(code, problemId, now)));

        inTransaction(() -> {
            assertThat(repository.lock(battleId).orElseThrow().version()).isZero();
            assertThat(repository.start(battleId, now.plusSeconds(5), now.plusSeconds(1805))).isOne();
            assertThat(version(battleId)).isEqualTo(1);
            // 제출이나 힌트를 넣는 트랜잭션이 부르는 것, 성적만 고칠 때 진행 중인 대결을 잡는 것.
            assertThat(repository.bumpVersion(battleId)).isOne();
            assertThat(repository.touch(battleId)).isOne();
            assertThat(version(battleId)).isEqualTo(3);
            // 낡은 version으로는 아무것도 쓰지 못한다.
            assertThat(repository.touch(battleId, 2)).isZero();
            assertThat(repository.startFinishing(battleId, 2)).isZero();
            assertThat(repository.finish(battleId, null, FinishReason.TIME_UP, now, 2)).isZero();
            assertThat(repository.forfeit(battleId, null, now, 2)).isZero();
            assertThat(version(battleId)).isEqualTo(3);
            // 읽은 version 그대로면 쓴다. 상태 조건도 본다(FINISHING에서는 기권하지 못한다).
            assertThat(repository.startFinishing(battleId, 3)).isOne();
            assertThat(repository.forfeit(battleId, null, now, 4)).isZero();
            assertThat(repository.finish(battleId, null, FinishReason.TIME_UP, now.plusSeconds(1806), 4)).isOne();
            assertThat(version(battleId)).isEqualTo(5);
            // 끝난 대결은 잡지 않는다(성적도 고치지 않는다).
            assertThat(repository.touch(battleId)).isZero();
            assertThat(repository.touch(battleId, 5)).isZero();
            // 조건부 UPDATE가 잡아 둔 끝내기는 그때 만든 version일 때만 고친다.
            assertThat(repository.correctClaimedFinish(battleId, 4, BattleStatus.FINISHING, null, null, null)).isZero();
            assertThat(repository.correctClaimedFinish(battleId, 5, BattleStatus.FINISHING, null, null, null)).isOne();
            assertThat(repository.finish(battleId, null, FinishReason.TIME_UP, now.plusSeconds(1807))).isOne();
            assertThat(version(battleId)).isEqualTo(7);

            assertThat(repository.cancel(cancelled, now)).isOne();
            assertThat(version(cancelled)).isEqualTo(1);
            return null;
        });

        Battle finished = repository.find(battleId).orElseThrow();
        assertThat(finished.status()).isEqualTo(BattleStatus.FINISHED);
        assertThat(finished.finishedAt()).isEqualTo(now.plusSeconds(1807));
        assertThat(finished.version()).isEqualTo(7);
    }

    /** 기권의 조건부 UPDATE는 IN_PROGRESS이고 종료 시각 전일 때만 끝낸다. 종료 시각 정각부터는 0행이다. */
    @Test
    void aForfeitOnlyEndsABattleThatIsInProgressBeforeItsEnd() {
        Instant now = Instant.parse("2026-12-03T11:00:00Z");
        Instant endsAt = now.plusSeconds(1805);
        long battleId = inTransaction(() -> new InviteCodes().insertUnique(code -> repository.insert(code, problemId, now)));

        inTransaction(() -> {
            repository.lock(battleId).orElseThrow();
            assertThat(repository.forfeit(battleId, null, now)).isZero(); // WAITING
            assertThat(repository.start(battleId, now.plusSeconds(5), endsAt)).isOne();
            assertThat(repository.forfeit(battleId, null, endsAt)).isZero(); // 종료 시각 정각
            assertThat(repository.forfeit(battleId, null, endsAt.minusMillis(1))).isOne();
            assertThat(repository.forfeit(battleId, null, endsAt.minusMillis(2))).isZero(); // 이미 끝났다
            return null;
        });

        Battle finished = repository.find(battleId).orElseThrow();
        assertThat(finished.finishReason()).isEqualTo(FinishReason.FORFEIT);
        assertThat(finished.finishedAt()).isEqualTo(endsAt.minusMillis(1));
    }

    /**
     * 조건부 UPDATE의 끝내기 잡기({@link BattleRepository#finishFrom})는 상태가 읽은 상태 그대로일 때만 끝낸다. IN_PROGRESS로
     * 읽고 잡으려는데 그사이 남이 FINISHING으로 바꿨으면 0행이다. 진행 중이 아닌 상태를 읽은 상태로 넘기는 것은 코드의 실수다.
     */
    @Test
    void aConditionalFinishClaimOnlyFinishesFromTheStatusItRead() {
        Instant now = Instant.parse("2026-12-03T12:00:00Z");
        long battleId = inTransaction(() -> new InviteCodes().insertUnique(code -> repository.insert(code, problemId, now)));

        inTransaction(() -> {
            repository.lock(battleId).orElseThrow();
            assertThat(repository.finishFrom(battleId, BattleStatus.IN_PROGRESS, null, FinishReason.TIME_UP, now))
                    .isZero(); // WAITING
            assertThat(repository.start(battleId, now, now.plusSeconds(1800))).isOne();
            assertThat(repository.startFinishing(battleId)).isOne();
            assertThat(repository.finishFrom(battleId, BattleStatus.IN_PROGRESS, null, FinishReason.TIME_UP, now))
                    .isZero(); // 남이 FINISHING으로 바꿨다
            assertThat(repository.finishFrom(battleId, BattleStatus.FINISHING, null, FinishReason.TIME_UP,
                    now.plusSeconds(1801))).isOne();
            assertThat(repository.finishFrom(battleId, BattleStatus.FINISHING, null, FinishReason.TIME_UP, now))
                    .isZero(); // 이미 끝났다
            assertThat(version(battleId)).isEqualTo(3);
            return null;
        });
        // @Repository의 예외 변환이 IllegalArgumentException을 InvalidDataAccessApiUsageException으로 감싸 던진다.
        assertThatThrownBy(() -> repository.finishFrom(battleId, BattleStatus.FINISHED, null, FinishReason.TIME_UP, now))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);

        Battle finished = repository.find(battleId).orElseThrow();
        assertThat(finished.status()).isEqualTo(BattleStatus.FINISHED);
        assertThat(finished.finishedAt()).isEqualTo(now.plusSeconds(1801));
    }

    private long version(long battleId) {
        return count("SELECT version FROM battles WHERE id = ?", battleId);
    }

    private <T> T inTransaction(Supplier<T> work) {
        return new TransactionTemplate(transactionManager).execute(status -> work.get());
    }

    private long count(String sql, Object... args) {
        return jdbcTemplate.queryForObject(sql, Long.class, args);
    }
}
