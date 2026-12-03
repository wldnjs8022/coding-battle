package com.codingbattle.api;

import com.codingbattle.api.aihint.AiHintAnswer;
import com.codingbattle.api.aihint.AiHintClient;
import com.codingbattle.api.aihint.AiHintFailedException;
import com.codingbattle.api.aihint.AiHintQuestion;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 통합 테스트에서 Claude 대신 AI 힌트에 답하는 가짜. 진짜 클라이언트(aihint.ClaudeAiHintClient)는 app.ai-hint.enabled=true일
 * 때만 생기는데, 통합 테스트는 그 설정을 끄고(IntegrationTest) 이것을 넣는다. 그래서 ANTHROPIC_API_KEY가 있어도 빌드는
 * Anthropic을 부르지 않는다.
 *
 * <p>FakeWorker처럼 질문의 코드로 동작을 정해 둔다. {@link #uniqueCode}로 테스트마다 다른 코드를 써야 서로 섞이지 않는다. 정해
 * 두지 않은 코드에는 {@link #DEFAULT_ANSWER}로 바로 답한다.
 *
 * <p>불릴 때마다 그 스레드에 트랜잭션이 열려 있는지, 스레드에 묶인 자원(커넥션, EntityManager)이 있는지 적어 둔다. AI를 기다리는
 * 동안 커넥션을 쥐지 않는다는 것을 테스트가 확인한다.
 */
public class FakeAiHintClient implements AiHintClient {

    public static final String DEFAULT_ANSWER = "합을 담는 변수의 자료형을 다시 보세요. 입력이 크면 범위를 넘을 수 있어요.";

    /** 테스트가 실패해서 latch를 풀어 주지 못해도 요청이 영영 묶여 있지 않게 하는 상한. */
    private static final Duration MAX_HOLD = Duration.ofSeconds(30);

    private static final Script UNSCRIPTED = new Script();

    private final Map<String, Script> scripts = new ConcurrentHashMap<>();
    private final List<Call> calls = new CopyOnWriteArrayList<>();

    /** 다른 테스트의 코드와 겹치지 않는 코드. label은 로그에서 알아보기 위한 것이다. */
    public static String uniqueCode(String label) {
        return "public class Main { } // ai " + label + " " + UUID.randomUUID();
    }

    /** code로 물으면 text로 답한다. */
    public void willAnswer(String code, String text) {
        script(code).answer = () -> text;
    }

    /** code로 물으면 release가 풀릴 때까지 답하지 않는다(AI가 생각하는 중). */
    public void holdUntil(String code, CountDownLatch release) {
        script(code).hold = release;
    }

    /** code로 물으면 쓸 만한 답을 받지 못한 것으로 끝낸다(시간 초과, API 에러 등). */
    public void willFail(String code, AiHintFailedException.Reason reason) {
        script(code).answer = () -> {
            throw new AiHintFailedException(reason, "the fake AI failed on purpose (" + reason + ")");
        };
    }

    /** code로 물으면 AiHintFailedException이 아닌 예외를 던진다(클라이언트의 실수). */
    public void willThrow(String code, RuntimeException exception) {
        script(code).answer = () -> {
            throw exception;
        };
    }

    /** code로 물으면 에러를 던진다. 예: SDK와 다른 라이브러리의 버전이 맞지 않을 때 나는 NoClassDefFoundError. */
    public void willThrow(String code, Error error) {
        script(code).answer = () -> {
            throw error;
        };
    }

    /** code로 물은 기록. 불린 순서대로다. */
    public List<Call> calls(String code) {
        return calls.stream().filter(call -> call.question().code().equals(code)).toList();
    }

    @Override
    public AiHintAnswer ask(AiHintQuestion question) {
        calls.add(new Call(question, TransactionSynchronizationManager.isActualTransactionActive(),
                !TransactionSynchronizationManager.getResourceMap().isEmpty(), Thread.currentThread().getName()));
        Script script = scripts.getOrDefault(question.code(), UNSCRIPTED);
        hold(script.hold);
        return new AiHintAnswer(script.answer.get(), "fake-model", false, 100, 20, Duration.ZERO);
    }

    private Script script(String code) {
        return scripts.computeIfAbsent(code, unused -> new Script());
    }

    private static void hold(CountDownLatch release) {
        if (release == null) {
            return;
        }
        try {
            if (!release.await(MAX_HOLD.toSeconds(), TimeUnit.SECONDS)) {
                throw new AiHintFailedException(AiHintFailedException.Reason.TIMEOUT,
                        "The test did not release the fake AI within " + MAX_HOLD);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiHintFailedException(AiHintFailedException.Reason.TIMEOUT, "Interrupted while holding", e);
        }
    }

    /**
     * 한 번 불린 기록.
     *
     * @param inTransaction  부른 스레드에 트랜잭션이 열려 있었는지
     * @param holdsResources 부른 스레드에 묶인 자원(DB 커넥션, EntityManager 등)이 있었는지
     */
    public record Call(AiHintQuestion question, boolean inTransaction, boolean holdsResources, String thread) {
    }

    /** 코드 하나에 대해 정해 둔 동작. 테스트 스레드가 쓰고 요청 스레드가 읽으므로 volatile이다. */
    private static final class Script {
        volatile CountDownLatch hold;
        volatile Supplier<String> answer = () -> DEFAULT_ANSWER;
    }
}
