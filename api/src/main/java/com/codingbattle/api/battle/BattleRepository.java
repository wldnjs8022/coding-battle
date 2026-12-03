package com.codingbattle.api.battle;

import com.codingbattle.api.aihint.AiHintQuestion;
import com.codingbattle.api.submission.SubmissionStatus;
import com.codingbattle.common.judge.Verdict;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 대결 테이블(battles, battle_participants)과 대결 제출을 읽고 쓰는 SQL. 엔티티 없이 SQL을 그대로 쓴다.
 *
 * <p>잠금과 상태 바꾸기의 약속. 방 만들기, 들어가기, 준비, 제출, 힌트 적기, 나가기는 모두 이렇게 한다(3단계 그대로). 5단계의
 * AI 힌트도 요청을 적는 트랜잭션, 답을 적는 트랜잭션, 실패를 적는 트랜잭션이 저마다 이렇게 한다. AI를 기다리는 몇 초는 이
 * 트랜잭션들 밖이다(AiHintService).
 * <ol>
 *   <li>트랜잭션을 READ COMMITTED로 연다.</li>
 *   <li>맨 먼저 대결 행을 잠근다({@link #lock}, SELECT ... FOR UPDATE). 같은 대결을 바꾸려는 다른 트랜잭션은 여기서
 *       줄을 선다.</li>
 *   <li>그다음에 참가자와 제출을 읽는다. READ COMMITTED에서는 문장마다 그때까지 커밋된 것을 보므로, 앞 사람이 커밋한
 *       결과를 모두 본다. (REPEATABLE READ에서 잠그기 전에 평범한 SELECT를 하면 그때의 스냅숏이 끝까지 보여서, 줄을 서는
 *       사이 앞 사람이 커밋한 것을 놓친다.)</li>
 *   <li>상태를 바꾸는 UPDATE는 기대한 상태일 때만 바꾸는 조건부 UPDATE다. 잠금으로 이미 줄을 세웠으니 대개 1행을 바꾸지만,
 *       잠그지 않고 부르는 실수가 있어도 같은 대결을 두 번 끝내지 못하게 하는 마지막 방어선이다. 바꾼 행 수를 돌려주고,
 *       1행을 바꾼 쪽만 소식을 보낸다.</li>
 * </ol>
 *
 * <p>대결을 끝내는 쪽(채점 결과, 1초마다 도는 확인, 힌트를 연 뒤의 확인, 기권)은 4단계부터 세 방법 중 하나로 한다
 * ({@link FinishStrategy}, {@link BattleFinisher}). 비관적 락은 위의 약속 그대로이고, 조건부 UPDATE와 낙관적 락은 잠그지 않고
 * 읽어 정한 뒤 쓸 때 행을 잡는다. 채점 결과는 쓸 것이 없어 보여도 잡는다. 어느 방법이든 끝내기와 FINISHING으로 바꾸기는 위의
 * 조건부 UPDATE(상태 조건)로 하고, 조건부 UPDATE는 끝내기의 상태 조건을 읽은 상태 하나로 좁히고({@link #finishFrom}), 낙관적
 * 락은 version 조건을 더한다. 그래서 어느 방법이든 같은 대결을 두 번 끝내지 못한다.
 *
 * <p>버전 규칙(V6의 version 열). 낙관적 락은 "읽은 version 그대로일 때만 쓴다"로 그사이의 변화를 알아챈다. 그래서
 * <ul>
 *   <li>대결 행을 바꾸는 문장은 모두 같은 문장에서 version을 1 올린다.</li>
 *   <li>대결 제출을 넣거나 힌트를 적거나 참가자의 성적을 고쳐 적는 트랜잭션은 같은 트랜잭션에서 {@link #bumpVersion}으로
 *       올린다(조건부 UPDATE나 버전 비교로 대결 행을 바꾸는 트랜잭션은 그 문장이 이미 올렸다).</li>
 *   <li>채점 결과의 트랜잭션은 바꿀 것이 없어 보여도 커밋하기 전에 대결 행을 쥔다. 비관적 락은 먼저 잠그고, 조건부 UPDATE는
 *       {@link #touch}로 잡고, 낙관적 락은 version을 비교해 올린다(BattleFinisher#reviewResult).</li>
 * </ul>
 * 올리지 않으면 위험한 것은 종료 시각 전에 들어온 새 제출(채점 중)이다. 못 본 채 정하면 "채점 중인 제출이 없다"며 시간
 * 종료(TIME_UP)로 끝낸다. 제출의 채점이 끝나는 것(submissions가 DONE이 되는 것)은 그 문장으로는 version을 올리지 않는다. 대신
 * 위의 셋째 줄이 지킨다. "못 본 쪽은 그 제출을 채점 중으로 보고 끝내기를 미룰 뿐"이라고 여기면 틀린다. 같은 대결의 채점 결과
 * 둘이 서로를 채점 중으로 본 채 행을 쥐지 않고 둘 다 커밋하면, 둘 다 반영됐는데 아무도 끝내지 않는다(다음 확인까지). 그 틈에
 * 온 기권은 낡은 성적으로 대결을 굳힌다. 힌트는 연 사람이 받을 수 있는 가장 좋은 점수를 올리기만 하고, 힌트를 적은 트랜잭션이
 * 행을 쥔 채 바로 확인한다. 그래도 규칙을 하나로 두려고 올린다. 5단계의 AI 힌트를 적는 트랜잭션도 글 힌트와 같은 까닭으로 올린다.
 *
 * <p>AI 힌트의 "받는 중" 표시(ai_hint_requested_at)를 적거나 지우는 트랜잭션은 version을 올리지 않는다. 버전 규칙이 지키려는
 * 것은 끝내기 방법들이 판정에 쓰는 입력(제출, 채점 결과, 힌트를 연 시각, 기권)이다. 이 표시는 참가자 행에 있어 함께 읽히지만
 * 판정에는 쓰지 않는다(BattleScoring과 FinishRules는 AI 힌트를 연 시각만 본다). 올리면 AI 힌트를 요청하고 실패할 때마다 그사이
 * 판정한 낙관적 락의 쓰기가 괜히 0행이 되어 다시 읽는다. 성적을 고쳐 쓰는 UPDATE({@link #updateOutcome})는 이 표시를 건드리지
 * 않으므로, 올리지 않아도 서로 덮어쓰지 않는다. 표시를 적고 지우는 일도 대결 행을 먼저 잠근 뒤에 한다(잠금 순서는 그대로).
 *
 * <p>DB의 DATETIME에는 UTC로 저장한다(application.yml의 connectionTimeZone). 읽을 때도 UTC로 보고 Instant로 바꾼다.
 */
@Repository
public class BattleRepository {

    private static final String BATTLE_COLUMNS = """
            id, invite_code, problem_id, status, created_at, starts_at, ends_at, finished_at, winner_user_id,
            finish_reason, version""";

    private final JdbcClient jdbcClient;

    public BattleRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /** 대결 행을 잠그고 읽는다. 트랜잭션이 끝날 때까지 같은 행을 잠그려는 다른 트랜잭션은 기다린다. */
    public Optional<Battle> lock(long battleId) {
        return jdbcClient.sql("SELECT " + BATTLE_COLUMNS + " FROM battles WHERE id = :id FOR UPDATE")
                .param("id", battleId)
                .query(BattleRepository::battle)
                .optional();
    }

    /** 초대 코드로 찾은 대결 행을 잠그고 읽는다. */
    public Optional<Battle> lockByInviteCode(String inviteCode) {
        return jdbcClient.sql("SELECT " + BATTLE_COLUMNS + " FROM battles WHERE invite_code = :code FOR UPDATE")
                .param("code", inviteCode)
                .query(BattleRepository::battle)
                .optional();
    }

    /**
     * 잠그지 않고 읽는다. 읽기만 하는 조회(GET)와, 잠그지 않고 읽은 뒤 쓸 때만 행을 잡는 끝내기 방법(조건부 UPDATE, 낙관적 락)이
     * 쓴다. 다른 트랜잭션이 이 행을 잠가 두었어도 기다리지 않고 마지막으로 커밋된 값을 읽는다.
     */
    public Optional<Battle> find(long battleId) {
        return jdbcClient.sql("SELECT " + BATTLE_COLUMNS + " FROM battles WHERE id = :id")
                .param("id", battleId)
                .query(BattleRepository::battle)
                .optional();
    }

    /** 진행 중(IN_PROGRESS)이거나 결과를 기다리는(FINISHING) 대결. 스케줄러가 하나씩 확인한다. */
    public List<Long> findRunningIds() {
        return jdbcClient.sql("SELECT id FROM battles WHERE status IN ('IN_PROGRESS', 'FINISHING') ORDER BY id")
                .query(Long.class)
                .list();
    }

    /**
     * 대결을 WAITING으로 만든다. 만든 대결의 id를 돌려준다. 초대 코드가 이미 있으면 UNIQUE 키에 걸려
     * {@link org.springframework.dao.DuplicateKeyException}이 난다. 이 문장만 실패하고 트랜잭션은 그대로 이어 쓸 수 있다
     * (MySQL은 중복 키 오류가 난 문장만 되돌린다). 그래서 새 코드로 다시 넣으면 된다({@link InviteCodes#insertUnique}).
     */
    public long insert(String inviteCode, long problemId, Instant createdAt) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcClient.sql("""
                        INSERT INTO battles (invite_code, problem_id, status, created_at)
                        VALUES (:code, :problemId, 'WAITING', :createdAt)""")
                .param("code", inviteCode)
                .param("problemId", problemId)
                .param("createdAt", createdAt)
                .update(keyHolder);
        // MySQL 드라이버는 새 id를 BigInteger로 돌려주므로 Number로 받아 long으로 바꾼다.
        return Objects.requireNonNull(keyHolder.getKey(), "generated id").longValue();
    }

    public void insertParticipant(long battleId, long userId, boolean host, Instant joinedAt) {
        jdbcClient.sql("""
                        INSERT INTO battle_participants (battle_id, user_id, host, ready, joined_at, wrong_count)
                        VALUES (:battleId, :userId, :host, FALSE, :joinedAt, 0)""")
                .param("battleId", battleId)
                .param("userId", userId)
                .param("host", host)
                .param("joinedAt", joinedAt)
                .update();
    }

    /**
     * 참가자와 닉네임. 방을 만든 사람이 먼저다. AI 힌트의 글(ai_hint_md)은 읽지 않는다. 끝내기 방법들이 1초마다 이 쿼리를 부르는데
     * 그 글은 판정에 쓰지 않는다. 화면에 보일 때만 {@link #findAiHintText}로 읽는다.
     */
    public List<Participant> findParticipants(long battleId) {
        return jdbcClient.sql("""
                        SELECT p.user_id, u.nickname, p.host, p.ready, p.joined_at, p.wrong_count, p.hint1_opened_at,
                               p.hint2_opened_at, p.ai_hint_requested_at, p.ai_hint_opened_at, p.solved_at,
                               p.solved_submission_id, p.score_seconds
                        FROM battle_participants p
                        JOIN users u ON u.id = p.user_id
                        WHERE p.battle_id = :battleId
                        ORDER BY p.host DESC, p.joined_at, p.user_id""")
                .param("battleId", battleId)
                .query(BattleRepository::participant)
                .list();
    }

    public boolean isParticipant(long battleId, long userId) {
        return jdbcClient.sql("SELECT COUNT(*) FROM battle_participants WHERE battle_id = :battleId AND user_id = :userId")
                .param("battleId", battleId)
                .param("userId", userId)
                .query(Long.class)
                .single() > 0;
    }

    /** userId가 들어가 있는, 아직 끝나지 않은(WAITING, IN_PROGRESS, FINISHING) 대결. 없으면 빈 값이다. */
    public Optional<Long> findActiveBattleIdOf(long userId) {
        return jdbcClient.sql("""
                        SELECT b.id
                        FROM battle_participants p
                        JOIN battles b ON b.id = p.battle_id
                        WHERE p.user_id = :userId AND b.status IN ('WAITING', 'IN_PROGRESS', 'FINISHING')
                        ORDER BY b.id DESC
                        LIMIT 1""")
                .param("userId", userId)
                .query(Long.class)
                .optional();
    }

    /**
     * 사용자 행을 잠근다. 사용자가 없으면 false다.
     *
     * <p>"한 사람은 끝나지 않은 대결에 하나만" 규칙을 지키려고 방 만들기와 들어가기에서 쓴다. 이 규칙은 "참여 중인 대결이
     * 있는지 읽고, 없으면 넣는다"라서, 같은 사람의 요청 둘(예: 만들기 버튼을 두 번 누름)이 동시에 읽으면 둘 다 "없다"를 보고
     * 둘 다 넣을 수 있다. 사용자 행을 먼저 잠그면 둘째 요청이 첫째가 커밋할 때까지 기다렸다가 첫째가 넣은 참가자를 본다.
     */
    public boolean lockUser(long userId) {
        return jdbcClient.sql("SELECT id FROM users WHERE id = :id FOR UPDATE")
                .param("id", userId)
                .query(Long.class)
                .optional()
                .isPresent();
    }

    /** 아직 준비하지 않은 참가자를 준비로 바꾼다. 바꾼 행 수(0 또는 1)를 돌려준다. */
    public int markReady(long battleId, long userId) {
        return jdbcClient.sql("""
                        UPDATE battle_participants SET ready = TRUE
                        WHERE battle_id = :battleId AND user_id = :userId AND ready = FALSE""")
                .param("battleId", battleId)
                .param("userId", userId)
                .update();
    }

    /** WAITING이면 시작 시각과 종료 시각을 정하고 IN_PROGRESS로 바꾼다. 바꾼 행 수를 돌려준다. */
    public int start(long battleId, Instant startsAt, Instant endsAt) {
        return jdbcClient.sql("""
                        UPDATE battles
                        SET status = 'IN_PROGRESS', starts_at = :startsAt, ends_at = :endsAt, version = version + 1
                        WHERE id = :id AND status = 'WAITING'""")
                .param("startsAt", startsAt)
                .param("endsAt", endsAt)
                .param("id", battleId)
                .update();
    }

    /** IN_PROGRESS면 FINISHING으로 바꾼다(시간은 끝났고 채점 중인 제출을 기다린다). 바꾼 행 수를 돌려준다. */
    public int startFinishing(long battleId) {
        return jdbcClient.sql("""
                        UPDATE battles SET status = 'FINISHING', version = version + 1
                        WHERE id = :id AND status = 'IN_PROGRESS'""")
                .param("id", battleId)
                .update();
    }

    /** {@link #startFinishing}과 같은데 version이 읽은 값 그대로일 때만 바꾼다(낙관적 락). */
    public int startFinishing(long battleId, long expectedVersion) {
        return jdbcClient.sql("""
                        UPDATE battles SET status = 'FINISHING', version = version + 1
                        WHERE id = :id AND status = 'IN_PROGRESS' AND version = :version""")
                .param("id", battleId)
                .param("version", expectedVersion)
                .update();
    }

    /**
     * 진행 중(IN_PROGRESS, FINISHING)이면 FINISHED로 바꾸고 승자와 이유를 적는다. 바꾼 행 수를 돌려준다. 1행을 바꾼
     * 트랜잭션만 승자를 알리고 종료 소식을 보낸다. 이미 끝난 대결이면 0행이라 두 번 끝나지 않는다. 대결 행을 쥔 채 끝내는
     * 쪽(비관적 락, 조건부 UPDATE의 확인 뒤)이 쓴다. 조건부 UPDATE가 잠그지 않고 정한 끝내기를 잡을 때는 {@link #finishFrom}이다.
     *
     * @param winnerUserId 이긴 사람. 무승부면 null
     */
    public int finish(long battleId, @Nullable Long winnerUserId, FinishReason reason, Instant finishedAt) {
        return jdbcClient.sql("""
                        UPDATE battles
                        SET status = 'FINISHED', winner_user_id = :winner, finish_reason = :reason, finished_at = :finishedAt,
                            version = version + 1
                        WHERE id = :id AND status IN ('IN_PROGRESS', 'FINISHING')""")
                .param("winner", winnerUserId)
                .param("reason", reason.name())
                .param("finishedAt", finishedAt)
                .param("id", battleId)
                .update();
    }

    /**
     * {@link #finish}와 같은데 상태가 expectedStatus 그대로일 때만 바꾼다. 조건부 UPDATE가 잠그지 않고 읽어 정한 끝내기를
     * 잡을 때만 쓴다. 1행이면 잡기 전의 상태가 판정에 쓴 상태(읽은 상태)와 같았다는 증거라서, 잡은 뒤의 확인이 그 상태에서
     * 다시 정할 수 있다. 그사이 누가 상태를 바꿨으면(예: 다른 확인이 FINISHING으로 바꿨다) 0행이다. 바꾼 행 수를 돌려준다.
     *
     * @param expectedStatus 판정할 때 읽은 상태. IN_PROGRESS나 FINISHING이다
     * @param winnerUserId   이긴 사람. 무승부면 null
     */
    public int finishFrom(long battleId, BattleStatus expectedStatus, @Nullable Long winnerUserId, FinishReason reason,
            Instant finishedAt) {
        if (!expectedStatus.isRunning()) {
            throw new IllegalArgumentException("Only a running battle can be finished, not one that is " + expectedStatus);
        }
        return jdbcClient.sql("""
                        UPDATE battles
                        SET status = 'FINISHED', winner_user_id = :winner, finish_reason = :reason, finished_at = :finishedAt,
                            version = version + 1
                        WHERE id = :id AND status = :expectedStatus""")
                .param("winner", winnerUserId)
                .param("reason", reason.name())
                .param("finishedAt", finishedAt)
                .param("id", battleId)
                .param("expectedStatus", expectedStatus.name())
                .update();
    }

    /** {@link #finish}와 같은데 version이 읽은 값 그대로일 때만 바꾼다(낙관적 락). 상태 조건도 그대로 둔다. */
    public int finish(long battleId, @Nullable Long winnerUserId, FinishReason reason, Instant finishedAt,
            long expectedVersion) {
        return jdbcClient.sql("""
                        UPDATE battles
                        SET status = 'FINISHED', winner_user_id = :winner, finish_reason = :reason, finished_at = :finishedAt,
                            version = version + 1
                        WHERE id = :id AND status IN ('IN_PROGRESS', 'FINISHING') AND version = :version""")
                .param("winner", winnerUserId)
                .param("reason", reason.name())
                .param("finishedAt", finishedAt)
                .param("id", battleId)
                .param("version", expectedVersion)
                .update();
    }

    /**
     * 기권으로 끝낸다. 진행 중(IN_PROGRESS)이고 종료 시각 전일 때만 바꾼다. 바꾼 행 수를 돌려준다. 기권을 받는 조건(카운트다운
     * 포함 진행 중, 종료 시각 전)을 WHERE에 그대로 넣어서, 잠그지 않고 읽은 뒤 이 문장으로 바로 행을 잡아도(조건부 UPDATE)
     * 받지 말아야 할 기권은 0행이 된다.
     */
    public int forfeit(long battleId, @Nullable Long winnerUserId, Instant now) {
        return jdbcClient.sql("""
                        UPDATE battles
                        SET status = 'FINISHED', winner_user_id = :winner, finish_reason = 'FORFEIT', finished_at = :now,
                            version = version + 1
                        WHERE id = :id AND status = 'IN_PROGRESS' AND ends_at > :now""")
                .param("winner", winnerUserId)
                .param("now", now)
                .param("id", battleId)
                .update();
    }

    /** {@link #forfeit}과 같은데 version이 읽은 값 그대로일 때만 바꾼다(낙관적 락). */
    public int forfeit(long battleId, @Nullable Long winnerUserId, Instant now, long expectedVersion) {
        return jdbcClient.sql("""
                        UPDATE battles
                        SET status = 'FINISHED', winner_user_id = :winner, finish_reason = 'FORFEIT', finished_at = :now,
                            version = version + 1
                        WHERE id = :id AND status = 'IN_PROGRESS' AND ends_at > :now AND version = :version""")
                .param("winner", winnerUserId)
                .param("now", now)
                .param("id", battleId)
                .param("version", expectedVersion)
                .update();
    }

    /**
     * 진행 중(IN_PROGRESS, FINISHING)인 대결의 version만 올린다. 상태는 그대로다. 바꾼 행 수를 돌려준다.
     *
     * <p>조건부 UPDATE 방법이 참가자의 성적만 고쳐 적을 때, 그리고 채점 결과의 트랜잭션이 바꿀 것이 없어 보일 때 대결 행을 잡는
     * 데 쓴다. 1행이면 이 트랜잭션이 대결 행의 잠금을 쥐어, 같은 대결에 제출하거나 힌트를 여는 트랜잭션(대결 행을 먼저 잠근다)과
     * 같은 대결의 다른 채점 결과와 줄을 선다. 끝난 대결이면 0행이라 끝난 대결의 성적을 고쳐 쓰지 않는다.
     */
    public int touch(long battleId) {
        return jdbcClient.sql("""
                        UPDATE battles SET version = version + 1
                        WHERE id = :id AND status IN ('IN_PROGRESS', 'FINISHING')""")
                .param("id", battleId)
                .update();
    }

    /**
     * {@link #touch}와 같은데 version이 읽은 값 그대로일 때만 올린다. 낙관적 락이 성적만 고쳐 적을 때와, 채점 결과가 바꿀 것이
     * 없을 때 쓴다.
     */
    public int touch(long battleId, long expectedVersion) {
        return jdbcClient.sql("""
                        UPDATE battles SET version = version + 1
                        WHERE id = :id AND status IN ('IN_PROGRESS', 'FINISHING') AND version = :version""")
                .param("id", battleId)
                .param("version", expectedVersion)
                .update();
    }

    /**
     * version을 1 올린다(버전 규칙). 대결 행을 이미 잠근 트랜잭션이 제출을 넣거나 힌트나 성적을 적은 뒤 부른다. 바꾼 행 수를
     * 돌려준다.
     */
    public int bumpVersion(long battleId) {
        return jdbcClient.sql("UPDATE battles SET version = version + 1 WHERE id = :id")
                .param("id", battleId)
                .update();
    }

    /**
     * 조건부 UPDATE로 잡아 둔 끝내기를 확인한 결과로 고친다. 이 트랜잭션이 방금 FINISHED로 바꾸고 아직 커밋하지 않은 행만
     * 고친다. version이 그때 이 트랜잭션이 만든 값(claimedVersion)이어야 한다는 조건이 그 증거다. 커밋 전이라 그 FINISHED는
     * 아무도 보지 못했다. 바꾼 행 수를 돌려준다.
     *
     * @param status       고친 상태. 끝내기가 맞되 이유나 승자가 달랐으면 FINISHED, 아니면 IN_PROGRESS나 FINISHING
     * @param winnerUserId FINISHED일 때 이긴 사람(무승부면 null). 아니면 null
     * @param reason       FINISHED일 때 끝난 이유. 아니면 null
     * @param finishedAt   FINISHED일 때 끝난 시각. 아니면 null
     */
    public int correctClaimedFinish(long battleId, long claimedVersion, BattleStatus status, @Nullable Long winnerUserId,
            @Nullable FinishReason reason, @Nullable Instant finishedAt) {
        return jdbcClient.sql("""
                        UPDATE battles
                        SET status = :status, winner_user_id = :winner, finish_reason = :reason, finished_at = :finishedAt,
                            version = version + 1
                        WHERE id = :id AND status = 'FINISHED' AND version = :claimedVersion""")
                .param("status", status.name())
                .param("winner", winnerUserId)
                .param("reason", reason == null ? null : reason.name())
                .param("finishedAt", finishedAt)
                .param("id", battleId)
                .param("claimedVersion", claimedVersion)
                .update();
    }

    /** WAITING이면 CANCELLED로 바꾼다(시작 전에 나가서 방이 닫혔다). 바꾼 행 수를 돌려준다. */
    public int cancel(long battleId, Instant finishedAt) {
        return jdbcClient.sql("""
                        UPDATE battles
                        SET status = 'CANCELLED', finish_reason = 'CANCELLED', finished_at = :finishedAt,
                            version = version + 1
                        WHERE id = :id AND status = 'WAITING'""")
                .param("finishedAt", finishedAt)
                .param("id", battleId)
                .update();
    }

    /** level단계 힌트를 아직 열지 않았으면 연 시각을 적는다. 바꾼 행 수를 돌려준다. */
    public int openHint(long battleId, long userId, int level, Instant openedAt) {
        // 열 이름은 매개변수로 넘길 수 없어서 단계마다 SQL을 따로 둔다.
        String column = switch (level) {
            case 1 -> "hint1_opened_at";
            case 2 -> "hint2_opened_at";
            default -> throw new IllegalArgumentException("No hint level " + level);
        };
        return jdbcClient.sql("UPDATE battle_participants SET " + column + " = :openedAt"
                        + " WHERE battle_id = :battleId AND user_id = :userId AND " + column + " IS NULL")
                .param("openedAt", openedAt)
                .param("battleId", battleId)
                .param("userId", userId)
                .update();
    }

    /**
     * AI 힌트를 받는 중이라고 적는다(요청이 시작한 시각). 아직 AI 힌트를 열지 않았고, 표시가 읽은 값(seen) 그대로일 때만
     * 바꾼다. seen은 비어 있었거나 버려진 요청의 시각이다. 대결 행을 잠근 트랜잭션이 확인한 뒤에 부르므로 대개 1행이지만, 같은
     * 사람의 두 요청이 둘 다 적지 못하게 하는 마지막 방어선이다. 바꾼 행 수를 돌려준다.
     *
     * @param seen 잠근 뒤에 읽은 표시. 비어 있었으면 null(MySQL의 {@code <=>}는 NULL끼리도 같다고 본다)
     */
    public int markAiHintRequested(long battleId, long userId, Instant requestedAt, @Nullable Instant seen) {
        return jdbcClient.sql("""
                        UPDATE battle_participants SET ai_hint_requested_at = :requestedAt
                        WHERE battle_id = :battleId AND user_id = :userId AND ai_hint_opened_at IS NULL
                          AND ai_hint_requested_at <=> :seen""")
                .param("requestedAt", requestedAt)
                .param("battleId", battleId)
                .param("userId", userId)
                .param("seen", seen)
                .update();
    }

    /**
     * AI 힌트를 적는다. 연 시각과 글을 적고 받는 중 표시를 지운다. 아직 열지 않았고 받는 중 표시가 이 요청의 것(claimedAt)일
     * 때만 바꾼다. 바꾼 행 수를 돌려준다.
     */
    public int openAiHint(long battleId, long userId, Instant claimedAt, Instant openedAt, String text) {
        return jdbcClient.sql("""
                        UPDATE battle_participants
                        SET ai_hint_opened_at = :openedAt, ai_hint_md = :text, ai_hint_requested_at = NULL
                        WHERE battle_id = :battleId AND user_id = :userId AND ai_hint_opened_at IS NULL
                          AND ai_hint_requested_at = :claimedAt""")
                .param("openedAt", openedAt)
                .param("text", text)
                .param("battleId", battleId)
                .param("userId", userId)
                .param("claimedAt", claimedAt)
                .update();
    }

    /**
     * AI 힌트를 받는 중 표시를 지운다. 표시가 이 요청의 것(claimedAt)일 때만 지운다. 이 요청이 너무 오래 걸려 다음 요청이 표시를
     * 덮어썼다면 그 표시는 건드리지 않는다. 바꾼 행 수를 돌려준다.
     */
    public int clearAiHintRequest(long battleId, long userId, Instant claimedAt) {
        return jdbcClient.sql("""
                        UPDATE battle_participants SET ai_hint_requested_at = NULL
                        WHERE battle_id = :battleId AND user_id = :userId AND ai_hint_requested_at = :claimedAt""")
                .param("battleId", battleId)
                .param("userId", userId)
                .param("claimedAt", claimedAt)
                .update();
    }

    /** 이 사람이 받은 AI 힌트의 글. 아직 없으면 빈 값이다. */
    public Optional<String> findAiHintText(long battleId, long userId) {
        return jdbcClient.sql("""
                        SELECT ai_hint_md FROM battle_participants
                        WHERE battle_id = :battleId AND user_id = :userId AND ai_hint_md IS NOT NULL""")
                .param("battleId", battleId)
                .param("userId", userId)
                .query(String.class)
                .optional();
    }

    /**
     * 이 사람의 대결 제출 중 채점이 끝난 가장 최근 것(제출 순서로)의 결과. AI 힌트에 넘긴다. 아직 없으면 빈 값이다. 판정, 처음
     * 틀린 테스트의 번호, 채점기의 설명만 읽는다. 모두 낸 사람이 이미 보는 값이다.
     */
    public Optional<AiHintQuestion.LastResult> findLatestJudgedSubmission(long battleId, long userId) {
        return jdbcClient.sql("""
                        SELECT verdict, failed_case, message
                        FROM submissions
                        WHERE battle_id = :battleId AND user_id = :userId AND status = 'DONE'
                        ORDER BY submitted_at DESC, id DESC
                        LIMIT 1""")
                .param("battleId", battleId)
                .param("userId", userId)
                .query((rs, rowNum) -> new AiHintQuestion.LastResult(
                        Verdict.valueOf(rs.getString("verdict")), rs.getString("failed_case"), rs.getString("message")))
                .optional();
    }

    /** 제출에서 다시 계산한 성적을 적는다. */
    public void updateOutcome(long battleId, long userId, int wrongCount, @Nullable Instant solvedAt,
            @Nullable Long solvedSubmissionId, @Nullable Integer scoreSeconds) {
        jdbcClient.sql("""
                        UPDATE battle_participants
                        SET wrong_count = :wrongCount, solved_at = :solvedAt, solved_submission_id = :solvedSubmissionId,
                            score_seconds = :score
                        WHERE battle_id = :battleId AND user_id = :userId""")
                .param("wrongCount", wrongCount)
                .param("solvedAt", solvedAt)
                .param("solvedSubmissionId", solvedSubmissionId)
                .param("score", scoreSeconds)
                .param("battleId", battleId)
                .param("userId", userId)
                .update();
    }

    /** 이 대결의 제출. 사람마다 오래된 것부터((submitted_at, id) 순서) 놓인다. */
    public List<BattleSubmission> findSubmissions(long battleId) {
        return jdbcClient.sql("""
                        SELECT id, user_id, submitted_at, status, verdict, failed_case, time_ms
                        FROM submissions
                        WHERE battle_id = :battleId
                        ORDER BY user_id, submitted_at, id""")
                .param("battleId", battleId)
                .query((rs, rowNum) -> new BattleSubmission(
                        rs.getLong("id"),
                        rs.getLong("user_id"),
                        instant(rs, "submitted_at"),
                        SubmissionStatus.valueOf(rs.getString("status")),
                        verdict(rs.getString("verdict")),
                        rs.getString("failed_case"),
                        rs.getObject("time_ms", Integer.class)))
                .list();
    }

    /** 채점이 끝난 제출 하나. 연습 제출이면 battleId가 null이다. 그런 제출이 없으면 빈 값이다. */
    public Optional<JudgedSubmission> findJudgedSubmission(long submissionId) {
        return jdbcClient.sql("""
                        SELECT id, battle_id, user_id, submitted_at, verdict, failed_case, time_ms, message
                        FROM submissions
                        WHERE id = :id AND status = 'DONE'""")
                .param("id", submissionId)
                .query((rs, rowNum) -> new JudgedSubmission(
                        rs.getLong("id"),
                        rs.getObject("battle_id", Long.class),
                        rs.getLong("user_id"),
                        instant(rs, "submitted_at"),
                        Verdict.valueOf(rs.getString("verdict")),
                        rs.getString("failed_case"),
                        rs.getObject("time_ms", Integer.class),
                        rs.getString("message")))
                .optional();
    }

    private static Battle battle(ResultSet rs, int rowNum) throws SQLException {
        String finishReason = rs.getString("finish_reason");
        return new Battle(
                rs.getLong("id"),
                rs.getString("invite_code"),
                rs.getLong("problem_id"),
                BattleStatus.valueOf(rs.getString("status")),
                instant(rs, "created_at"),
                instant(rs, "starts_at"),
                instant(rs, "ends_at"),
                instant(rs, "finished_at"),
                rs.getObject("winner_user_id", Long.class),
                finishReason == null ? null : FinishReason.valueOf(finishReason),
                rs.getLong("version"));
    }

    private static Participant participant(ResultSet rs, int rowNum) throws SQLException {
        return new Participant(
                rs.getLong("user_id"),
                rs.getString("nickname"),
                rs.getBoolean("host"),
                rs.getBoolean("ready"),
                instant(rs, "joined_at"),
                rs.getInt("wrong_count"),
                new HintOpenings(
                        instant(rs, "hint1_opened_at"), instant(rs, "hint2_opened_at"), instant(rs, "ai_hint_opened_at")),
                instant(rs, "ai_hint_requested_at"),
                instant(rs, "solved_at"),
                rs.getObject("solved_submission_id", Long.class),
                rs.getObject("score_seconds", Integer.class));
    }

    private static @Nullable Verdict verdict(@Nullable String value) {
        return value == null ? null : Verdict.valueOf(value);
    }

    /** DATETIME은 시간대 없이 읽히므로, 저장할 때의 시간대(UTC)를 붙여 Instant로 바꾼다. */
    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    /**
     * 채점이 끝난 제출. 대결 소식(SUBMISSION_RESULT)에 판정과 함께 보낼 값까지 읽는다.
     *
     * @param battleId 대결 제출이면 그 대결, 연습 제출이면 null
     */
    public record JudgedSubmission(
            long id,
            @Nullable Long battleId,
            long userId,
            Instant submittedAt,
            Verdict verdict,
            @Nullable String failedCase,
            @Nullable Integer timeMs,
            @Nullable String message) {
    }
}
