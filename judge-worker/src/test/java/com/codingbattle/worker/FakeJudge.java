package com.codingbattle.worker;

import com.codingbattle.common.judge.Verdict;
import com.codingbattle.judge.Judge;
import com.codingbattle.judge.JudgeRequest;
import com.codingbattle.judge.JudgeResult;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

/**
 * 통합 테스트에서 진짜 채점기(DockerJudge) 대신 쓰는 채점기. 제출 코드 문자열마다 돌려줄 결과를 미리 정해 둔다.
 * 정해 두지 않은 코드는 바로 AC를 돌려준다.
 *
 * <p>모든 통합 테스트가 이 객체 하나를 같이 쓴다. {@link #uniqueCode}로 테스트마다 다른 코드를 써야 서로 섞이지 않는다.
 */
public class FakeJudge implements Judge {

    public static final JudgeResult ACCEPTED = new JudgeResult(Verdict.AC, null, 1, null);
    /** 워커를 끄는 신호에 채점이 끊겼을 때 진짜 채점기가 돌려주는 것과 같은 결과. */
    public static final JudgeResult INTERRUPTED =
            new JudgeResult(Verdict.SYSTEM_ERROR, null, null, "채점이 중단됐어요.", true);

    /** 테스트가 실패해서 latch를 풀어 주지 못해도 consumer 스레드가 영영 묶여 있지 않게 하는 상한. */
    private static final Duration MAX_HOLD = Duration.ofSeconds(30);

    /** 코드마다 "몇 번째 채점인가(1부터)"를 받아 결과를 돌려주는 대본. */
    private final Map<String, IntFunction<JudgeResult>> scripts = new ConcurrentHashMap<>();
    private final Map<String, JudgeRequest> requests = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> judgeCounts = new ConcurrentHashMap<>();

    /** 다른 테스트의 코드와 겹치지 않는 제출 코드. label은 로그에서 알아보기 위한 것이다. */
    public static String uniqueCode(String label) {
        return "public class Main { } // " + label + " " + UUID.randomUUID();
    }

    /** code를 채점할 때마다 results를 차례로 돌려준다. 다 쓰면 마지막 것을 계속 돌려준다. */
    public void willReturn(String code, JudgeResult... results) {
        scripts.put(code, call -> results[Math.min(call, results.length) - 1]);
    }

    /** code를 채점하면 release가 풀릴 때까지 기다렸다가 result를 돌려준다. 그동안 요청은 ack되지 않은 채로 있다. */
    public void willWaitThenReturn(String code, CountDownLatch release, JudgeResult result) {
        scripts.put(code, call -> {
            hold(release);
            return result;
        });
    }

    /** code를 채점할 때마다 exception을 던진다. */
    public void willThrow(String code, RuntimeException exception) {
        scripts.put(code, call -> {
            throw exception;
        });
    }

    /** code를 채점한 횟수. 채점기에 들어오자마자 센다(붙잡아 두는 동안에도 이미 센 상태다). */
    public int timesJudged(String code) {
        AtomicInteger count = judgeCounts.get(code);
        return count == null ? 0 : count.get();
    }

    /** code를 마지막으로 채점할 때 받은 요청. 채점한 적이 없으면 null이다. */
    public JudgeRequest requestFor(String code) {
        return requests.get(code);
    }

    @Override
    public JudgeResult judge(JudgeRequest request) {
        String code = request.sourceCode();
        requests.put(code, request);
        int call = judgeCounts.computeIfAbsent(code, unused -> new AtomicInteger()).incrementAndGet();
        return scripts.getOrDefault(code, unscripted -> ACCEPTED).apply(call);
    }

    private static void hold(CountDownLatch release) {
        try {
            if (!release.await(MAX_HOLD.toSeconds(), TimeUnit.SECONDS)) {
                throw new IllegalStateException("The test did not release the fake judge within " + MAX_HOLD);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while holding a request", e);
        }
    }
}
