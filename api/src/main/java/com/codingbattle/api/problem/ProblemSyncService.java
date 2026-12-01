package com.codingbattle.api.problem;

import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.ProblemLoader;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * problems/ 폴더를 DB의 problems 테이블에 반영한다. 폴더가 원본이고 DB는 그 사본이다.
 */
@Service
public class ProblemSyncService implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ProblemSyncService.class);

    private final ProblemRepository problemRepository;
    private final ProblemsProperties problemsProperties;
    private final TransactionTemplate transactionTemplate;
    private final ProblemLoader problemLoader = new ProblemLoader();

    public ProblemSyncService(
            ProblemRepository problemRepository,
            ProblemsProperties problemsProperties,
            PlatformTransactionManager transactionManager) {
        this.problemRepository = problemRepository;
        this.problemsProperties = problemsProperties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /** 애플리케이션이 뜰 때 한 번 실행된다. 여기서 예외가 나면 애플리케이션이 시작되지 않는다. */
    @Override
    public void run(ApplicationArguments args) {
        sync(problemsProperties.resolveDir());
    }

    /**
     * problemsDir의 문제들을 slug 기준으로 DB에 반영한다. 새 문제는 넣고, 내용이 바뀐 문제는 고치고,
     * 같은 문제는 건드리지 않는다. 폴더에서 사라진 문제는 지우지 않고 경고만 남긴다.
     *
     * @throws com.codingbattle.common.problem.ProblemFormatException 형식이 틀린 문제가 있을 때. 이때는 DB를 바꾸지 않는다
     */
    public SyncResult sync(Path problemsDir) {
        // 파일을 모두 읽고 검사한 뒤에 DB를 건드린다. 그래서 형식이 틀린 문제가 하나라도 있으면 아무것도 바뀌지 않는다.
        List<ProblemDefinition> definitions = problemLoader.loadAll(problemsDir);

        // run()처럼 같은 클래스 안에서 부르면 @Transactional이 걸리지 않는다(프록시를 거치지 않아서).
        // 그래서 TransactionTemplate으로 트랜잭션 범위를 직접 정한다.
        SyncResult result = transactionTemplate.execute(status -> upsert(definitions));

        for (String slug : result.missingSlugs()) {
            log.warn("Problem '{}' is in the database but not in {}. Keeping the row.", slug, problemsDir);
        }
        log.info("Synced problems from {}: {} inserted, {} updated, {} unchanged",
                problemsDir, result.inserted(), result.updated(), result.unchanged());
        return result;
    }

    private SyncResult upsert(List<ProblemDefinition> definitions) {
        Instant now = Instant.now();
        Map<String, Problem> existingBySlug = new HashMap<>();
        for (Problem problem : problemRepository.findAll()) {
            existingBySlug.put(problem.getSlug(), problem);
        }

        int inserted = 0;
        int updated = 0;
        int unchanged = 0;
        for (ProblemDefinition definition : definitions) {
            Problem existing = existingBySlug.remove(definition.slug());
            if (existing == null) {
                problemRepository.save(new Problem(definition, now));
                inserted++;
            } else if (existing.updateFrom(definition, now)) {
                // 바뀐 필드는 트랜잭션이 커밋될 때 JPA 변경 감지로 UPDATE된다. save()를 다시 부를 필요가 없다.
                updated++;
            } else {
                unchanged++;
            }
        }
        List<String> missingSlugs = existingBySlug.keySet().stream().sorted().toList();
        return new SyncResult(inserted, updated, unchanged, missingSlugs);
    }

    /**
     * @param missingSlugs DB에는 있지만 폴더에서 사라진 문제
     */
    public record SyncResult(int inserted, int updated, int unchanged, List<String> missingSlugs) {
    }
}
