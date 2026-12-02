package com.codingbattle.api.submission;

import com.codingbattle.api.problem.Problem;
import com.codingbattle.api.user.User;
import com.codingbattle.common.judge.Verdict;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 제출 하나. 연습 제출이면 battleId가 비어 있고, 대결에서 낸 제출이면 그 대결의 id가 들어 있다. 코드는 저장한 뒤로 바뀌지
 * 않는다. 상태와 채점 결과는 {@link SubmissionStatusUpdater}의 조건부 UPDATE로만 바꾸기 때문에 이 엔티티에는 값을 바꾸는
 * 메서드가 없다.
 */
@Entity
@Table(name = "submissions")
public class Submission {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 제출을 읽을 때마다 사용자와 문제까지 읽지 않도록 LAZY로 둔다. 문제가 필요한 쿼리는 JOIN FETCH로 함께 읽는다.
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", updatable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "problem_id", updatable = false)
    private Problem problem;

    /**
     * 대결에서 낸 제출이면 그 대결의 id, 연습 제출이면 null. 대결 쪽(battle 패키지)은 JPA 엔티티 없이 SQL로 다루므로 연관
     * 관계 대신 id만 둔다.
     */
    @Column(updatable = false)
    private Long battleId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private Language language;

    // String은 기본으로 VARCHAR(255)에 매핑된다. 마이그레이션의 MEDIUMTEXT, TEXT와 맞추려고 열 타입을 적는다.
    @Column(nullable = false, updatable = false, columnDefinition = "MEDIUMTEXT")
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private SubmissionStatus status;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private Verdict verdict;

    /** 처음 틀린 테스트케이스 이름(예: "07"). */
    @Column(length = 8)
    private String failedCase;

    /** 가장 오래 걸린 테스트케이스의 실행 시간(ms). */
    private Integer timeMs;

    @Column(columnDefinition = "TEXT")
    private String message;

    @Column(nullable = false, updatable = false)
    private Instant submittedAt;

    private Instant judgedAt;

    protected Submission() {
        // JPA가 쓰는 기본 생성자
    }

    /** 연습 제출. */
    public Submission(User user, Problem problem, String code, Instant submittedAt) {
        this(user, problem, code, submittedAt, null);
    }

    /** @param battleId 대결에서 낸 제출이면 그 대결의 id. 연습 제출이면 null */
    public Submission(User user, Problem problem, String code, Instant submittedAt, Long battleId) {
        this.user = user;
        this.problem = problem;
        this.battleId = battleId;
        this.language = Language.JAVA;
        this.code = code;
        this.status = SubmissionStatus.PENDING;
        this.submittedAt = submittedAt;
    }

    public Long getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public Problem getProblem() {
        return problem;
    }

    public Long getBattleId() {
        return battleId;
    }

    public Language getLanguage() {
        return language;
    }

    public String getCode() {
        return code;
    }

    public SubmissionStatus getStatus() {
        return status;
    }

    public Verdict getVerdict() {
        return verdict;
    }

    public String getFailedCase() {
        return failedCase;
    }

    public Integer getTimeMs() {
        return timeMs;
    }

    public String getMessage() {
        return message;
    }

    public Instant getSubmittedAt() {
        return submittedAt;
    }

    public Instant getJudgedAt() {
        return judgedAt;
    }
}
