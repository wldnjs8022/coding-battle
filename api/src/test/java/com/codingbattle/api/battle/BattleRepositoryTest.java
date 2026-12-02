package com.codingbattle.api.battle;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 대결 SQL이 약속한 것을 진짜 MySQL로 확인한다. 초대 코드가 겹쳐도 같은 트랜잭션 안에서 다시 넣을 수 있는지, 상태를 바꾸는
 * UPDATE가 기대한 상태에서만 1행을 바꾸는지(두 번 시작하거나 두 번 끝나지 않는지).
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

    private <T> T inTransaction(Supplier<T> work) {
        return new TransactionTemplate(transactionManager).execute(status -> work.get());
    }

    private long count(String sql, Object... args) {
        return jdbcTemplate.queryForObject(sql, Long.class, args);
    }
}
