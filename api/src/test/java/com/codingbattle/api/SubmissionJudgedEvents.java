package com.codingbattle.api;

import com.codingbattle.api.submission.SubmissionJudgedEvent;
import com.codingbattle.common.judge.Verdict;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 통합 테스트에서 {@link SubmissionJudgedEvent}를 제출마다 센다. "결과가 꼭 한 번 반영됐다"를 이벤트 수로 확인한다.
 *
 * <p>3단계의 점수 계산처럼 결과를 쓴 트랜잭션 안에서도 받고({@link #publishedCount}), 커밋된 뒤에도 받는다({@link #of}).
 * 트랜잭션 안에서 받을 때 일부러 실패해서, 리스너가 실패하면 결과도 롤백되고 메시지가 다시 배달되는지 볼 수 있다.
 */
public class SubmissionJudgedEvents {

    private final Map<Long, List<Verdict>> committed = new ConcurrentHashMap<>();
    private final Map<Long, AtomicInteger> published = new ConcurrentHashMap<>();
    private final Set<Long> failOnce = ConcurrentHashMap.newKeySet();

    /** 커밋된 반영마다 받은 판정. 롤백된 반영은 반영된 것이 아니므로 들어 있지 않다. */
    public List<Verdict> of(long submissionId) {
        return committed.getOrDefault(submissionId, List.of());
    }

    /** 이벤트가 난 횟수. 나중에 롤백된 반영의 이벤트도 센다. */
    public int publishedCount(long submissionId) {
        AtomicInteger count = published.get(submissionId);
        return count == null ? 0 : count.get();
    }

    /** 이 제출의 이벤트를 처음 받으면 예외를 던진다. 결과를 받아 점수를 매기던 쪽이 실패한 것과 같다. */
    public void failOnceWhenJudged(long submissionId) {
        failOnce.add(submissionId);
    }

    @EventListener
    public void onPublished(SubmissionJudgedEvent event) {
        published.computeIfAbsent(event.submissionId(), unused -> new AtomicInteger()).incrementAndGet();
        if (failOnce.remove(event.submissionId())) {
            throw new IllegalStateException("Listener failure injected by the test for submission " + event.submissionId());
        }
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onCommitted(SubmissionJudgedEvent event) {
        committed.computeIfAbsent(event.submissionId(), unused -> new CopyOnWriteArrayList<>()).add(event.verdict());
    }
}
