package com.codingbattle.api.battle;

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
 * <p>잠금과 상태 바꾸기의 약속(대결을 바꾸는 트랜잭션은 모두 이렇게 한다):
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
 * <p>DB의 DATETIME에는 UTC로 저장한다(application.yml의 connectionTimeZone). 읽을 때도 UTC로 보고 Instant로 바꾼다.
 */
@Repository
public class BattleRepository {

    private static final String BATTLE_COLUMNS = """
            id, invite_code, problem_id, status, created_at, starts_at, ends_at, finished_at, winner_user_id,
            finish_reason""";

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

    /** 잠그지 않고 읽는다. 읽기만 하는 조회(GET)에서 쓴다. */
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

    /** 참가자와 닉네임. 방을 만든 사람이 먼저다. */
    public List<Participant> findParticipants(long battleId) {
        return jdbcClient.sql("""
                        SELECT p.user_id, u.nickname, p.host, p.ready, p.joined_at, p.wrong_count, p.hint1_opened_at,
                               p.hint2_opened_at, p.solved_at, p.solved_submission_id, p.score_seconds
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
                        UPDATE battles SET status = 'IN_PROGRESS', starts_at = :startsAt, ends_at = :endsAt
                        WHERE id = :id AND status = 'WAITING'""")
                .param("startsAt", startsAt)
                .param("endsAt", endsAt)
                .param("id", battleId)
                .update();
    }

    /** IN_PROGRESS면 FINISHING으로 바꾼다(시간은 끝났고 채점 중인 제출을 기다린다). 바꾼 행 수를 돌려준다. */
    public int startFinishing(long battleId) {
        return jdbcClient.sql("UPDATE battles SET status = 'FINISHING' WHERE id = :id AND status = 'IN_PROGRESS'")
                .param("id", battleId)
                .update();
    }

    /**
     * 진행 중(IN_PROGRESS, FINISHING)이면 FINISHED로 바꾸고 승자와 이유를 적는다. 바꾼 행 수를 돌려준다. 1행을 바꾼
     * 트랜잭션만 승자를 알리고 종료 소식을 보낸다. 이미 끝난 대결이면 0행이라 두 번 끝나지 않는다.
     *
     * @param winnerUserId 이긴 사람. 무승부면 null
     */
    public int finish(long battleId, @Nullable Long winnerUserId, FinishReason reason, Instant finishedAt) {
        return jdbcClient.sql("""
                        UPDATE battles
                        SET status = 'FINISHED', winner_user_id = :winner, finish_reason = :reason, finished_at = :finishedAt
                        WHERE id = :id AND status IN ('IN_PROGRESS', 'FINISHING')""")
                .param("winner", winnerUserId)
                .param("reason", reason.name())
                .param("finishedAt", finishedAt)
                .param("id", battleId)
                .update();
    }

    /** WAITING이면 CANCELLED로 바꾼다(시작 전에 나가서 방이 닫혔다). 바꾼 행 수를 돌려준다. */
    public int cancel(long battleId, Instant finishedAt) {
        return jdbcClient.sql("""
                        UPDATE battles SET status = 'CANCELLED', finish_reason = 'CANCELLED', finished_at = :finishedAt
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
                finishReason == null ? null : FinishReason.valueOf(finishReason));
    }

    private static Participant participant(ResultSet rs, int rowNum) throws SQLException {
        return new Participant(
                rs.getLong("user_id"),
                rs.getString("nickname"),
                rs.getBoolean("host"),
                rs.getBoolean("ready"),
                instant(rs, "joined_at"),
                rs.getInt("wrong_count"),
                new HintOpenings(instant(rs, "hint1_opened_at"), instant(rs, "hint2_opened_at")),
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
