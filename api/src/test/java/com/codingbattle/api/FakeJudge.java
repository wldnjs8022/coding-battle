package com.codingbattle.api;

import com.codingbattle.judge.Judge;
import com.codingbattle.judge.JudgeRequest;
import com.codingbattle.judge.JudgeResult;
import com.codingbattle.judge.Verdict;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 통합 테스트에서 진짜 채점기(DockerJudge) 대신 쓰는 채점기. 제출 코드 문자열마다 돌려줄 결과를 미리 정해 둔다.
 * 정해 두지 않은 코드는 바로 AC를 돌려준다.
 *
 * <p>모든 통합 테스트가 이 객체 하나를 같이 쓴다. {@link #uniqueCode}로 테스트마다 다른 코드를 써야 서로 섞이지 않는다.
 */
public class FakeJudge implements Judge {

    public static final JudgeResult ACCEPTED = new JudgeResult(Verdict.AC, null, 1, null);

    /** 테스트가 실패해서 latch를 풀어 주지 못해도 채점 스레드가 영영 묶여 있지 않게 하는 상한. */
    private static final Duration MAX_HOLD = Duration.ofSeconds(30);

    private final Map<String, Function<JudgeRequest, JudgeResult>> scripts = new ConcurrentHashMap<>();
    private final Map<String, JudgeRequest> requests = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> judgeCounts = new ConcurrentHashMap<>();
    private final Set<String> judgedInsideTransaction = ConcurrentHashMap.newKeySet();

    /** 다른 테스트의 코드와 겹치지 않는 제출 코드. label은 로그에서 알아보기 위한 것이다. */
    public static String uniqueCode(String label) {
        return "public class Main { } // " + label + " " + UUID.randomUUID();
    }

    /** code를 채점하면 result를 돌려준다. */
    public void willReturn(String code, JudgeResult result) {
        scripts.put(code, request -> result);
    }

    /** code를 채점하면 release가 풀릴 때까지 기다렸다가 result를 돌려준다. 그동안 제출은 JUDGING에 머문다. */
    public void willWaitThenReturn(String code, CountDownLatch release, JudgeResult result) {
        scripts.put(code, request -> {
            hold(release);
            return result;
        });
    }

    /** code를 채점하면 exception을 던진다. */
    public void willThrow(String code, RuntimeException exception) {
        scripts.put(code, request -> {
            throw exception;
        });
    }

    public boolean hasJudged(String code) {
        return timesJudged(code) > 0;
    }

    /** code를 채점한 횟수. 채점기에 들어오자마자 센다(붙잡아 두는 동안에도 이미 센 상태다). */
    public int timesJudged(String code) {
        AtomicInteger count = judgeCounts.get(code);
        return count == null ? 0 : count.get();
    }

    /** code를 채점할 때 받은 요청. 채점한 적이 없으면 null이다. */
    public JudgeRequest requestFor(String code) {
        return requests.get(code);
    }

    /** code를 채점하는 동안 트랜잭션이 열려 있었는지. 열려 있었다면 채점하는 내내 DB 커넥션을 쥐고 있었다는 뜻이다. */
    public boolean judgedInsideTransaction(String code) {
        return judgedInsideTransaction.contains(code);
    }

    @Override
    public JudgeResult judge(JudgeRequest request) {
        String code = request.sourceCode();
        requests.put(code, request);
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            judgedInsideTransaction.add(code);
        }
        judgeCounts.computeIfAbsent(code, unused -> new AtomicInteger()).incrementAndGet();
        return scripts.getOrDefault(code, unscripted -> ACCEPTED).apply(request);
    }

    private static void hold(CountDownLatch release) {
        try {
            if (!release.await(MAX_HOLD.toSeconds(), TimeUnit.SECONDS)) {
                throw new IllegalStateException("The test did not release the fake judge within " + MAX_HOLD);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while holding a submission", e);
        }
    }
}
