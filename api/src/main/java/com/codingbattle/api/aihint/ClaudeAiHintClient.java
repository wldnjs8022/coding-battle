package com.codingbattle.api.aihint;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.LogLevel;
import com.anthropic.errors.AnthropicInvalidDataException;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaRefusalStopDetails;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaTextBlock;
import com.anthropic.models.beta.messages.BetaUsage;
import com.anthropic.models.beta.messages.MessageCreateParams;
import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Claude(Anthropic 공식 Java SDK)로 AI 힌트를 묻는다. app.ai-hint.enabled=true일 때만 만들어진다({@link AiHintConfig}).
 *
 * <p>요청의 모양(claude-api 스킬의 Claude Opus 5.5 규칙을 따른다):
 * <ul>
 *   <li>모델과 effort는 설정(app.ai-hint.model, effort)에서 온다. effort는 모델마다 기본값이 달라서(Opus 5.5는 medium) 늘
 *       보낸다.</li>
 *   <li>thinking은 보내지 않는다. Opus 5.5는 늘 생각하고(adaptive), disabled나 budget_tokens를 보내면 400이다. temperature,
 *       top_p, top_k, 어시스턴트 미리 채우기(prefill)도 400이라 보내지 않는다.</li>
 *   <li>max_tokens는 {@value #MAX_TOKENS}다. 생각한 토큰도 여기에 들지만 값은 쓴 만큼만 낸다. 답은 짧아도 생각할 몫이 있어야
 *       답이 잘리지 않는다.</li>
 *   <li>스트리밍하지 않는다. 짧은 답 하나를 받아 한 번에 적으므로 나눠 받을 까닭이 없다.</li>
 *   <li>안전 분류기가 요청을 거절하면(stop_reason이 refusal) 서버가 다른 모델로 다시 답하게 한다. 베타 messages 엔드포인트에
 *       server-side-fallback-2026-07-01 헤더와 fallbacks: "default"를 보낸다. 고정한 SDK(3.12.0)에 이 값이 있다
 *       (MessageCreateParams.Builder#fallbacksDefault). 어느 모델이 답했는지는 로그에 남긴다. 그래도 거절되면 실패다.</li>
 *   <li>SDK의 재시도는 끈다(maxRetries 0). 실패하면 벌점 없이 끝나고 참가자가 다시 누르면 된다. 재시도하면 기다리는 시간이
 *       timeout의 몇 배가 될 수 있다.</li>
 * </ul>
 *
 * <p>답을 읽을 때는 stop_reason부터 본다. end_turn이 아니면(refusal, max_tokens 등) 글이 있어도 쓰지 않는다. 거절된 답은 비어
 * 있거나 중간에 끊겼고, max_tokens는 글이 잘린 것이다. 꼭 있어야 할 값이 없거나 모양이 다른 답도 실패(INCOMPLETE)다. SDK는
 * 응답 검증을 켜지 않으면 값을 꺼낼 때에야 그것을 알린다(AnthropicInvalidDataException).
 *
 * <p>부를 때마다 로그를 한 줄 남긴다. 대결, 사람, 모델, 걸린 시간, 입출력 토큰, stop_reason이다. 코드, 프롬프트, 힌트의 글,
 * 키는 남기지 않는다. SDK 자체의 로그와 OpenTelemetry 추적은 코드에서 끈다. SDK는 환경 변수(ANTHROPIC_LOG 등)를 보고 요청과
 * 응답을 찍거나 추적에 담을 수 있는데, 요청에는 참가자의 코드가 있어서 환경 변수에 맡기지 않는다.
 *
 * <p>토큰은 시도마다 적힌 usage.iterations를 모두 더한다({@link Tokens}). 다른 모델로 넘어간 호출에서 usage의 맨 위 값은 답을
 * 낸 시도의 것뿐이라서, 그것만 적으면 비용 기록이 실제보다 적게 나온다.
 */
public class ClaudeAiHintClient implements AiHintClient, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ClaudeAiHintClient.class);

    /** 답 하나의 최대 토큰(생각 포함). */
    static final long MAX_TOKENS = 16_000;

    /** SDK가 꼭 있어야 할 값이 빠진 답을 읽을 때 내는 설명. 값의 이름만 있다({@link #unreadable}). */
    private static final Pattern MISSING_FIELD = Pattern.compile("`\\w+` is (not set|null)");

    private final AiHintProperties properties;
    private final Function<MessageCreateParams, BetaMessage> messages;
    private final Runnable close;

    /**
     * @param messages 요청 하나를 보내고 답을 받는 함수. 실제로는 SDK의 client.beta().messages()::create이고, 테스트는 SDK의
     *                 응답 객체를 돌려주거나 SDK의 예외를 던지는 함수를 넣는다(네트워크 없이)
     * @param close    닫을 때 할 일
     */
    ClaudeAiHintClient(AiHintProperties properties, Function<MessageCreateParams, BetaMessage> messages, Runnable close) {
        this.properties = properties;
        this.messages = messages;
        this.close = close;
    }

    /**
     * 설정대로 SDK 클라이언트를 만든다. 키는 여기서 SDK에만 넘기고 다른 곳에 두지 않는다. fromEnv()를 쓰지 않으므로 SDK가
     * 환경 변수나 프로필에서 다른 자격 증명을 찾아 쓰지 않는다. 만들기만 해서는 네트워크를 쓰지 않는다.
     */
    static ClaudeAiHintClient connect(AiHintProperties properties) {
        AnthropicClient client = AnthropicOkHttpClient.builder()
                .apiKey(properties.apiKey())
                // 한 번 부를 때 기다리는 최대 시간. 넘기면 SDK가 예외를 던지고 실패(AI_HINT_FAILED)가 된다.
                .timeout(properties.timeout())
                .maxRetries(0)
                // SDK 자체의 로그와 추적은 끈다(클래스 설명). 로그는 ask()가 남기는 한 줄뿐이다.
                .logLevel(LogLevel.OFF)
                .openTelemetry(false)
                .build();
        return new ClaudeAiHintClient(properties, params -> client.beta().messages().create(params), client::close);
    }

    @Override
    public AiHintAnswer ask(AiHintQuestion question) {
        MessageCreateParams params = paramsFor(AiHintPrompt.of(question));
        long started = System.nanoTime();
        BetaMessage message;
        try {
            message = messages.apply(params);
        } catch (RuntimeException e) {
            AiHintFailedException failure = failureOf(e);
            log.warn("AI hint call failed: battle {}, user {}, model {}, {} ms, {}: {}", question.battleId(),
                    question.userId(), properties.model(), millisSince(started), failure.getReason(), failure.getMessage());
            throw failure;
        }
        Duration latency = Duration.ofNanos(System.nanoTime() - started);
        try {
            return read(question, message, latency);
        } catch (AnthropicInvalidDataException e) {
            // SDK는 답의 값을 꺼낼 때에야 모양을 검사한다(응답 검증을 켜지 않았다). 꼭 있어야 할 값(usage, model 등)이 없거나
            // 모양이 다른 답이다. 다른 실패처럼 이 호출의 한 줄을 남기고 실패로 바꾼다. SDK의 예외는 원인으로 달지 않는다. 그
            // 설명에는 받은 값(힌트의 글)이 들어 있을 수 있어서, 나중에 누가 원인까지 찍어도 새지 않게 한다.
            AiHintFailedException failure = new AiHintFailedException(AiHintFailedException.Reason.INCOMPLETE,
                    "unreadable answer (" + unreadable(e) + ")");
            log.warn("AI hint call failed: battle {}, user {}, model {}, {} ms, {}: {}", question.battleId(),
                    question.userId(), properties.model(), latency.toMillis(), failure.getReason(), failure.getMessage());
            throw failure;
        }
    }

    /** 받은 답을 읽는다. 쓸 수 없으면 실패를 던진다. 읽다가 SDK가 모양이 틀렸다고 하면 그 예외가 그대로 나간다. */
    private AiHintAnswer read(AiHintQuestion question, BetaMessage message, Duration latency) {
        Tokens tokens = Tokens.of(message.usage());
        boolean fallback = servedByFallback(message);
        String stopReason = message.stopReason().map(BetaStopReason::asString).orElse("none");
        String model = message.model().asString();
        AiHintFailedException failure = failureOf(message);
        if (failure != null) {
            log.warn("AI hint call gave no usable answer: battle {}, user {}, model {}{}, {} ms, {}, stop reason {}{}",
                    question.battleId(), question.userId(), model, fallback ? " (fallback)" : "", latency.toMillis(),
                    tokens, stopReason, refusalCategory(message));
            throw failure;
        }
        // 글은 성공 줄을 남기기 전에 꺼낸다. 글을 꺼내지 못하는 답이 성공 줄과 실패 줄을 함께 남기지 않게 하려는 것이다.
        String text = textOf(message);
        log.info("AI hint call: battle {}, user {}, model {}{}, {} ms, {}, stop reason {}",
                question.battleId(), question.userId(), model, fallback ? " (fallback)" : "", latency.toMillis(),
                tokens, stopReason);
        return new AiHintAnswer(text, model, fallback, tokens.input(), tokens.output(), latency);
    }

    /**
     * SDK가 답을 읽지 못한 까닭을 로그에 남길 글. "`usage` is not set"처럼 빠진 값의 이름만 말하는 설명은 그대로 쓴다. 다른
     * 설명("`content` is invalid, received ...")에는 받은 값, 곧 힌트의 글이 들어 있을 수 있어서 예외의 종류만 쓴다.
     */
    static String unreadable(AnthropicInvalidDataException e) {
        String message = e.getMessage();
        return message != null && MISSING_FIELD.matcher(message).matches() ? message : e.getClass().getSimpleName();
    }

    /** 보낼 요청. thinking, temperature 같은 것은 일부러 넣지 않는다(클래스 설명). */
    MessageCreateParams paramsFor(AiHintPrompt prompt) {
        return MessageCreateParams.builder()
                .model(properties.model())
                .maxTokens(MAX_TOKENS)
                .system(prompt.system())
                .addUserMessage(prompt.user())
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.of(properties.effort())).build())
                .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                .fallbacksDefault()
                .build();
    }

    /** 답의 글 조각(text block)을 모두 이어 붙인다. 생각(thinking) 조각과 다른 모델로 넘어간 자리(fallback)는 글이 아니다. */
    static String textOf(BetaMessage message) {
        return message.content().stream()
                .flatMap(block -> block.text().stream())
                .map(BetaTextBlock::text)
                .collect(Collectors.joining());
    }

    /** 쓸 수 없는 답이면 그 까닭, 쓸 수 있으면 null. stop_reason이 end_turn일 때만 쓴다. */
    static AiHintFailedException failureOf(BetaMessage message) {
        BetaStopReason stopReason = message.stopReason().orElse(null);
        if (stopReason == null) {
            return new AiHintFailedException(AiHintFailedException.Reason.INCOMPLETE, "the answer had no stop reason");
        }
        return switch (stopReason.value()) {
            case END_TURN -> null;
            case REFUSAL -> new AiHintFailedException(AiHintFailedException.Reason.REFUSED,
                    "the model declined to answer" + refusalCategory(message));
            default -> new AiHintFailedException(AiHintFailedException.Reason.INCOMPLETE,
                    "the answer stopped with " + stopReason.asString());
        };
    }

    /** SDK의 예외를 실패로 바꾼다. 무엇이든 참가자에게는 같은 503이지만 로그에서 까닭을 가려 본다. */
    static AiHintFailedException failureOf(RuntimeException e) {
        if (e instanceof AiHintFailedException failure) {
            return failure;
        }
        if (e instanceof AnthropicServiceException service) {
            // 상태 코드, 에러 종류, 요청 id와 API가 준 설명(예: 모델 이름이 틀렸다)을 남긴다. API의 설명은 요청의 구조를 말할 뿐
            // 보낸 글을 옮겨 적지 않는다. 키는 헤더로만 나가서 SDK의 예외에 들어가지 않는다.
            String type = service.type().map(Object::toString).orElse("unknown");
            String requestId = service.requestId().orElse("none");
            String detail = service.apiMessage().map(text -> ": " + shorten(text)).orElse("");
            return new AiHintFailedException(AiHintFailedException.Reason.API_ERROR,
                    "HTTP " + service.statusCode() + " " + type + " (request " + requestId + ")" + detail, e);
        }
        if (e instanceof AnthropicIoException) {
            boolean timedOut = hasCause(e, InterruptedIOException.class);
            return new AiHintFailedException(
                    timedOut ? AiHintFailedException.Reason.TIMEOUT : AiHintFailedException.Reason.NETWORK,
                    (timedOut ? "timed out" : "could not reach the API") + " (" + e.getClass().getSimpleName() + ")", e);
        }
        return new AiHintFailedException(AiHintFailedException.Reason.API_ERROR,
                "unexpected " + e.getClass().getSimpleName(), e);
    }

    /** 처음 고른 모델이 거절해서 다른 모델이 답했는지. usage.iterations에 fallback_message가 있으면 그렇다. */
    static boolean servedByFallback(BetaMessage message) {
        return message.usage().iterations().stream()
                .flatMap(iterations -> iterations.stream())
                .anyMatch(BetaUsage.Iteration::isFallbackMessage);
    }

    /**
     * 한 번 부르는 데 든 토큰. 다른 모델로 넘어갔으면 시도가 여럿이고(거절한 시도, 대신 답한 시도), usage의 맨 위 값은 답을 낸
     * 시도의 것뿐이다. 시도마다의 값은 usage.iterations에만 있으므로 그것을 모두 더한다. 거절된 시도도 갈래에 따라 값을 낸다.
     * iterations가 없으면 시도가 하나라서 맨 위 값을 그대로 쓴다.
     *
     * @param attempts 시도 수. 1보다 크면 로그에 적는다
     */
    record Tokens(long input, long output, int attempts) {

        static Tokens of(BetaUsage usage) {
            List<BetaUsage.Iteration> iterations = usage.iterations().orElse(List.of());
            if (!iterations.isEmpty()) {
                try {
                    return new Tokens(iterations.stream().mapToLong(BetaUsage.Iteration::inputTokens).sum(),
                            iterations.stream().mapToLong(BetaUsage.Iteration::outputTokens).sum(), iterations.size());
                } catch (AnthropicInvalidDataException e) {
                    // 시도 하나에 토큰 수가 빠져 있다(이 SDK가 모르는 모양). 기록하다가 값을 치른 답을 버리지 않도록 맨 위
                    // 값으로 적는다.
                    log.warn("Could not read the token counts of every attempt; logging the last attempt's only");
                }
            }
            return new Tokens(usage.inputTokens(), usage.outputTokens(), 1);
        }

        /** 로그에 넣는 글. 예: "2400 input tokens, 345 output tokens over 2 attempts". */
        @Override
        public String toString() {
            return input + " input tokens, " + output + " output tokens"
                    + (attempts > 1 ? " over " + attempts + " attempts" : "");
        }
    }

    private static String refusalCategory(BetaMessage message) {
        return message.stopDetails()
                .flatMap(BetaRefusalStopDetails::category)
                .map(category -> " (category " + category.asString() + ")")
                .orElse("");
    }

    private static String shorten(String text) {
        String oneLine = text.replaceAll("\\s+", " ").strip();
        return oneLine.length() <= 200 ? oneLine : oneLine.substring(0, 200) + "…";
    }

    private static boolean hasCause(Throwable e, Class<? extends Throwable> type) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return true;
            }
        }
        return false;
    }

    private static long millisSince(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
    }

    @Override
    public void close() {
        close.run();
    }
}
