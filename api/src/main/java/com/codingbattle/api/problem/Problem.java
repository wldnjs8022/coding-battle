package com.codingbattle.api.problem;

import com.codingbattle.common.problem.ProblemDefinition;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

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

    /*
     * 힌트(hints.md의 "## " 제목마다 하나) 중 앞의 두 개. 없으면 null이다. 대결에서는 연 사람에게
     * (POST /api/battles/{id}/hints), 연습 화면에서는 끝나지 않은 대결에 참여하지 않은 사람에게 한 단계씩
     * (GET /api/problems/{slug}/hints/{level}, practice.PracticeHintController) 보여 준다. 문제 상세
     * (ProblemDetailResponse)에는 수(hintCount)만 나간다.
     *
     * 힌트를 어디에 둘지: 제목과 본문처럼 DB에 둔다. 힌트를 열 때마다 문제 폴더를 다시 읽으면 테스트케이스까지 모두 읽고
     * 해시를 다시 내야 하고(ProblemLoader는 폴더를 통째로 읽는다), 그사이 폴더가 바뀌었으면 화면의 본문과 다른 판의 힌트가
     * 나간다. 메모리에만 두면 폴더에서 사라진 문제(DB에는 남는다)의 힌트를 잃는다. DB에 두면 문제의 다른 값과 같은 때(api가
     * 뜰 때) 같은 방법(ProblemSyncService)으로 맞춰진다. 대결은 힌트를 2단계까지만 쓰므로 두 개만 둔다.
     */
    @Column(columnDefinition = "MEDIUMTEXT")
    private String hint1Md;

    @Column(columnDefinition = "MEDIUMTEXT")
    private String hint2Md;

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
                && testsetHash.equals(definition.testsetHash())
                && Objects.equals(hint1Md, hintOf(definition, 1))
                && Objects.equals(hint2Md, hintOf(definition, 2));
    }

    private void copyContentFrom(ProblemDefinition definition) {
        this.title = definition.title();
        this.statementMd = definition.statementMd();
        this.timeLimitMs = definition.timeLimitMs();
        this.memoryMb = definition.memoryMb();
        this.testsetHash = definition.testsetHash();
        this.hint1Md = hintOf(definition, 1);
        this.hint2Md = hintOf(definition, 2);
    }

    /** level단계 힌트(1부터). 폴더에 그만큼 힌트가 없으면 null이다. */
    private static String hintOf(ProblemDefinition definition, int level) {
        return definition.hints().size() >= level ? definition.hints().get(level - 1) : null;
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

    /** 대결과 연습 화면에서 쓰는 글 힌트를 1단계부터 차례로. 힌트가 없으면 빈 목록이고, 많아야 두 개다. */
    public List<String> getHints() {
        List<String> hints = new ArrayList<>(2);
        if (hint1Md != null) {
            hints.add(hint1Md);
            if (hint2Md != null) {
                hints.add(hint2Md);
            }
        }
        return List.copyOf(hints);
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
