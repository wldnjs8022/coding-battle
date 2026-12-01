package com.codingbattle.api.problem;

import com.codingbattle.common.problem.ProblemDefinition;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * problems/{slug}/ 폴더를 DB에 옮겨 둔 것. 원본은 폴더이고, 이 행은 {@link ProblemSyncService}가 맞춰 둔다.
 */
@Entity
@Table(name = "problems")
public class Problem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false, length = 64)
    private String slug;

    @Column(nullable = false, length = 100)
    private String title;

    // String은 기본으로 VARCHAR(255)에 매핑된다. 마이그레이션의 MEDIUMTEXT와 맞추려고 열 타입을 적는다.
    @Column(nullable = false, columnDefinition = "MEDIUMTEXT")
    private String statementMd;

    @Column(nullable = false)
    private int timeLimitMs;

    @Column(nullable = false)
    private int memoryMb;

    /** 테스트케이스 전체의 SHA-256(16진수 64자). 테스트 데이터가 바뀌었는지 알아내는 데 쓴다. */
    @Column(nullable = false, columnDefinition = "CHAR(64)")
    private String testsetHash;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    protected Problem() {
        // JPA가 쓰는 기본 생성자
    }

    public Problem(ProblemDefinition definition, Instant now) {
        this.slug = definition.slug();
        copyContentFrom(definition);
        this.createdAt = now;
        this.updatedAt = now;
    }

    /**
     * 폴더에서 읽은 내용과 다른 값이 있으면 모두 바꾸고 updatedAt을 now로 올린 뒤 true를 돌려준다.
     * 내용이 같으면 아무것도 바꾸지 않으므로 UPDATE 쿼리도 나가지 않는다.
     */
    public boolean updateFrom(ProblemDefinition definition, Instant now) {
        if (hasSameContentAs(definition)) {
            return false;
        }
        copyContentFrom(definition);
        this.updatedAt = now;
        return true;
    }

    private boolean hasSameContentAs(ProblemDefinition definition) {
        return title.equals(definition.title())
                && statementMd.equals(definition.statementMd())
                && timeLimitMs == definition.timeLimitMs()
                && memoryMb == definition.memoryMb()
                && testsetHash.equals(definition.testsetHash());
    }

    private void copyContentFrom(ProblemDefinition definition) {
        this.title = definition.title();
        this.statementMd = definition.statementMd();
        this.timeLimitMs = definition.timeLimitMs();
        this.memoryMb = definition.memoryMb();
        this.testsetHash = definition.testsetHash();
    }

    public Long getId() {
        return id;
    }

    public String getSlug() {
        return slug;
    }

    public String getTitle() {
        return title;
    }

    public String getStatementMd() {
        return statementMd;
    }

    public int getTimeLimitMs() {
        return timeLimitMs;
    }

    public int getMemoryMb() {
        return memoryMb;
    }

    public String getTestsetHash() {
        return testsetHash;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
