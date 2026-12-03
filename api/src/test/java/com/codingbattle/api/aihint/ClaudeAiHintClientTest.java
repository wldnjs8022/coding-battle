package com.codingbattle.api.aihint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

import com.anthropic.core.JsonValue;
import com.anthropic.core.ObjectMappers;
import com.anthropic.core.http.Headers;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.InternalServerException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.codingbattle.common.judge.Verdict;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * Claude 클라이언트가 보내는 요청의 모양과, 받은 답(stop_reason, 거절, 끊긴 답)과 SDK 예외를 어떻게 다루는지. 네트워크는 쓰지
 * 않는다. 요청은 SDK가 실제로 보낼 JSON 본문으로 바꿔 보고, 답은 API가 보내는 모양의 JSON을 SDK의 JSON 매퍼로 읽어 만든다.
 * 예외도 SDK의 예외 클래스를 그대로 던진다.
 */
@ExtendWith(OutputCaptureExtension.class)
class ClaudeAiHintClientTest {

    /** 진짜 키가 아니다. 로그에 나오는지만 본다. */
    private static final String FAKE_KEY = "sk-ant-test-not-a-real-key-5d1c";

    private static final String CODE = "public class Main { /* player-code-marker-91f2 */ }";

    private static final AiHintQuestion QUESTION = new AiHintQuestion(7, 42, "두 수의 합을 구하시오.", 1000, 128,
            List.of("1단계 힌트", "2단계 힌트"), CODE, new AiHintQuestion.LastResult(Verdict.WA, "03", null));

    private final AiHintProperties properties =
            new AiHintProperties(true, FAKE_KEY, "claude-opus-5-5", "medium", Duration.ofSeconds(60));

    /**
     * Opus 5.5의 규칙대로 보낸다. 모델, max_tokens 16000, 시스템 프롬프트, 사용자 메시지 하나, effort는 늘, 거절되면 서버가 다른
     * 모델로 넘기게(fallbacks: "default"와 그 베타 헤더). thinking, temperature, top_p, top_k는 보내지 않는다(400이다).
     */
    @Test
    void theRequestFollowsTheOpus55Rules() throws IOException {
        AtomicReference<MessageCreateParams> sent = new AtomicReference<>();
        ClaudeAiHintClient client = client(params -> {
            sent.set(params);
            return message(answer("end_turn", "[{\"type\": \"text\", \"text\": \"힌트예요.\", \"citations\": null}]"));
        });

        client.ask(QUESTION);

        MessageCreateParams params = sent.get();
        assertThat(params.betas()).hasValue(List.of(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01));
        JsonNode body = ObjectMappers.jsonMapper().readTree(ObjectMappers.jsonMapper().writeValueAsString(params._body()));
        assertThat(body.get("model").asText()).isEqualTo("claude-opus-5-5");
        assertThat(body.get("max_tokens").asLong()).isEqualTo(16_000);
        assertThat(body.get("messages")).hasSize(1);
        assertThat(body.get("messages").get(0).get("role").asText()).isEqualTo("user");
        // 프롬프트는 AiHintPrompt가 만든 그대로다. 참가자 쪽 태그의 이름 끝 글자는 요청마다 무작위라서 보낸 것에서 읽어 맞춘다.
        String content = body.get("messages").get(0).get("content").asText();
        Matcher tag = Pattern.compile("<player_code_([0-9a-f]{12})>").matcher(content);
        assertThat(tag.find()).isTrue();
        String suffix = tag.group(1);
        AiHintPrompt expected = AiHintPrompt.of(QUESTION, () -> suffix);
        assertThat(content).isEqualTo(expected.user());
        assertThat(body.get("system").asText()).isEqualTo(expected.system());
        assertThat(body.get("output_config").get("effort").asText()).isEqualTo("medium");
        assertThat(body.get("fallbacks").asText()).isEqualTo("default");
        assertThat(body.has("thinking")).isFalse();
        assertThat(body.has("temperature")).isFalse();
        assertThat(body.has("top_p")).isFalse();
        assertThat(body.has("top_k")).isFalse();
        assertThat(body.has("stream")).isFalse();
    }

    /**
     * stop_reason이 end_turn인 답만 쓴다. 글 조각을 모두 이어 붙이고, 생각(thinking) 조각은 뺀다. 로그는 한 줄이고 대결, 사람,
     * 모델, 걸린 시간, 토큰 수, stop_reason이 있다. 코드, 프롬프트, 힌트의 글, 키는 없다.
     */
    @Test
    void anAnswerThatEndedNormallyIsUsedAndLoggedWithoutItsText(CapturedOutput output) {
        ClaudeAiHintClient client = client(params -> message(answer("end_turn", """
                [{"type": "thinking", "thinking": "", "signature": "sig"},
                 {"type": "text", "text": "합을 int에 담으면 넘쳐요.", "citations": null},
                 {"type": "text", "text": " 자료형을 다시 보세요.", "citations": null}]""")));

        AiHintAnswer answer = client.ask(QUESTION);

        assertThat(answer.text()).isEqualTo("합을 int에 담으면 넘쳐요. 자료형을 다시 보세요.");
        assertThat(answer.model()).isEqualTo("claude-opus-5-5");
        assertThat(answer.fallback()).isFalse();
        assertThat(answer.inputTokens()).isEqualTo(1200);
        assertThat(answer.outputTokens()).isEqualTo(345);
        assertThat(output.getOut()).contains("AI hint call: battle 7, user 42, model claude-opus-5-5,")
                .contains("1200 input tokens, 345 output tokens, stop reason end_turn")
                .doesNotContain("player-code-marker-91f2")
                .doesNotContain("합을 int에 담으면")
                .doesNotContain("두 수의 합을 구하시오")
                .doesNotContain(FAKE_KEY);
    }

    /** 거절(refusal)은 글이 있어도 쓰지 않는다. 다른 모델로 넘겨도 거절됐다는 뜻이다. 거절의 갈래는 로그에 남긴다. */
    @Test
    void aRefusalIsAFailure(CapturedOutput output) {
        ClaudeAiHintClient client = client(params -> message(answer("refusal", "[]").replace(
                "\"stop_details\": null",
                "\"stop_details\": {\"type\": \"refusal\", \"category\": \"cyber\", \"explanation\": null,"
                        + " \"fallback_credit_token\": null, \"fallback_has_prefill_claim\": null,"
                        + " \"recommended_model\": null}")));

        assertThatThrownBy(() -> client.ask(QUESTION))
                .asInstanceOf(type(AiHintFailedException.class))
                .satisfies(failure -> assertThat(failure.getReason()).isEqualTo(AiHintFailedException.Reason.REFUSED));
        assertThat(output.getOut()).contains("stop reason refusal").contains("category cyber");
    }

    /** max_tokens로 끊긴 답은 글이 잘린 것이라 쓰지 않는다. end_turn이 아닌 것은 모두 그렇다. */
    @Test
    void anAnswerThatDidNotEndNormallyIsAFailure() {
        for (String stopReason : List.of("max_tokens", "pause_turn", "model_context_window_exceeded")) {
            ClaudeAiHintClient client = client(params -> message(answer(stopReason,
                    "[{\"type\": \"text\", \"text\": \"합을 int에 담으면\", \"citations\": null}]")));

            assertThatThrownBy(() -> client.ask(QUESTION))
                    .asInstanceOf(type(AiHintFailedException.class))
                    .satisfies(failure -> assertThat(failure.getReason())
                            .isEqualTo(AiHintFailedException.Reason.INCOMPLETE));
        }
    }

    /**
     * 처음 고른 모델이 거절해서 다른 모델이 답했으면(fallbacks: "default") 그 답을 쓰고, 어느 모델이 답했는지 남긴다. 넘어간
     * 자리(fallback 조각)는 글이 아니다. 토큰은 두 시도(거절한 시도와 대신 답한 시도)를 더한 값이다. usage의 맨 위 값(1200, 345)은
     * 답을 낸 시도의 것뿐이라 그것만 적으면 비용 기록이 적게 나온다.
     */
    @Test
    void anAnswerFromTheFallbackModelIsUsedAndNamed(CapturedOutput output) {
        String json = answer("end_turn", """
                [{"type": "fallback", "from": {"model": "claude-opus-5-5"}, "to": {"model": "claude-opus-4-8"},
                  "trigger": {"type": "refusal", "category": "cyber"}},
                 {"type": "text", "text": "반복문의 끝 조건을 보세요.", "citations": null}]""")
                .replace("\"model\": \"claude-opus-5-5\", \"content\"", "\"model\": \"claude-opus-4-8\", \"content\"")
                .replace("\"iterations\": null", """
                        "iterations": [
                          {"type": "message", "model": "claude-opus-5-5", "input_tokens": 1200, "output_tokens": 0,
                           "cache_creation": null, "cache_creation_input_tokens": 0, "cache_read_input_tokens": 0},
                          {"type": "fallback_message", "model": "claude-opus-4-8", "input_tokens": 1200,
                           "output_tokens": 345, "cache_creation": null, "cache_creation_input_tokens": 0,
                           "cache_read_input_tokens": 0}]""");
        ClaudeAiHintClient client = client(params -> message(json));

        AiHintAnswer answer = client.ask(QUESTION);

        assertThat(answer.text()).isEqualTo("반복문의 끝 조건을 보세요.");
        assertThat(answer.model()).isEqualTo("claude-opus-4-8");
        assertThat(answer.fallback()).isTrue();
        assertThat(answer.inputTokens()).isEqualTo(2400);
        assertThat(answer.outputTokens()).isEqualTo(345);
        assertThat(output.getOut()).contains("model claude-opus-4-8 (fallback)")
                .contains("2400 input tokens, 345 output tokens over 2 attempts, stop reason end_turn");
    }

    /**
     * 시도마다의 토큰 수를 읽지 못해도(이 SDK가 모르는 모양) 답은 버리지 않는다. 값을 치른 답을 기록 때문에 503으로 만들지 않게
     * usage의 맨 위 값으로 적는다.
     */
    @Test
    void unreadableAttemptTokensDoNotCostTheAnswer(CapturedOutput output) {
        ClaudeAiHintClient client = client(params -> message(answer("end_turn",
                "[{\"type\": \"text\", \"text\": \"반복문의 끝 조건을 보세요.\", \"citations\": null}]")
                .replace("\"iterations\": null",
                        "\"iterations\": [{\"type\": \"message\", \"model\": \"claude-opus-5-5\", \"output_tokens\": 345}]")));

        AiHintAnswer answer = client.ask(QUESTION);

        assertThat(answer.text()).isEqualTo("반복문의 끝 조건을 보세요.");
        assertThat(answer.inputTokens()).isEqualTo(1200);
        assertThat(output.getOut()).contains("1200 input tokens, 345 output tokens, stop reason end_turn");
    }

    /**
     * SDK는 답의 값을 꺼낼 때에야 모양을 검사한다. 꼭 있어야 할 값(usage)이 빠진 답과 모양이 다른 답(content가 글자)은
     * 실패(INCOMPLETE)이고, 다른 실패처럼 이 호출의 한 줄을 남긴다. 빠진 값의 이름은 남기지만, 모양이 틀린 값의 설명에는 받은
     * 값(힌트의 글)이 들어 있어서 남기지 않는다. 글을 꺼내지 못한 답은 성공 줄도 남기지 않는다.
     */
    @Test
    void anUnreadableAnswerIsAFailureLoggedWithoutItsContent(CapturedOutput output) {
        ClaudeAiHintClient withoutUsage = client(params -> message(answer("end_turn",
                "[{\"type\": \"text\", \"text\": \"반복문의 끝 조건을 보세요.\", \"citations\": null}]")
                .replace("\"usage\":", "\"not_usage\":")));
        ClaudeAiHintClient textAsContent = client(params -> message(answer("end_turn", "\"secret-hint-text-4e1a\"")));

        for (ClaudeAiHintClient client : List.of(withoutUsage, textAsContent)) {
            assertThatThrownBy(() -> client.ask(QUESTION))
                    .asInstanceOf(type(AiHintFailedException.class))
                    .satisfies(failure -> assertThat(failure.getReason()).isEqualTo(AiHintFailedException.Reason.INCOMPLETE));
        }
        assertThat(output.getOut())
                .contains("AI hint call failed: battle 7, user 42, model claude-opus-5-5,")
                .contains("INCOMPLETE: unreadable answer (`usage` is not set)")
                .contains("INCOMPLETE: unreadable answer (AnthropicInvalidDataException)")
                .doesNotContain("secret-hint-text-4e1a")
                .doesNotContain("AI hint call: battle");
    }

    /** SDK의 예외는 모두 실패다. 까닭(시간 초과, 네트워크, API 에러)은 로그에서 가려 보고, 키와 코드는 남기지 않는다. */
    @Test
    void sdkErrorsBecomeFailures(CapturedOutput output) {
        RateLimitException rateLimited = RateLimitException.builder()
                .headers(Headers.builder().put("request-id", "req_test_429").build())
                .body(JsonValue.from(Map.of("type", "error",
                        "error", Map.of("type", "rate_limit_error", "message", "Number of requests has exceeded your rate limit"))))
                .build();
        InternalServerException overloaded = InternalServerException.builder()
                .statusCode(529)
                .headers(Headers.builder().build())
                .body(JsonValue.from(Map.of("type", "error", "error", Map.of("type", "overloaded_error", "message", "Overloaded"))))
                .build();

        assertThat(failureFor(rateLimited)).satisfies(failure -> {
            assertThat(failure.getReason()).isEqualTo(AiHintFailedException.Reason.API_ERROR);
            assertThat(failure.getMessage()).contains("HTTP 429").contains("req_test_429").contains("rate limit");
        });
        assertThat(failureFor(overloaded)).satisfies(failure -> {
            assertThat(failure.getReason()).isEqualTo(AiHintFailedException.Reason.API_ERROR);
            assertThat(failure.getMessage()).contains("HTTP 529");
        });
        assertThat(failureFor(new AnthropicIoException("Request failed", new SocketTimeoutException("timeout"))).getReason())
                .isEqualTo(AiHintFailedException.Reason.TIMEOUT);
        assertThat(failureFor(new AnthropicIoException("Request failed", new IOException("connection reset"))).getReason())
                .isEqualTo(AiHintFailedException.Reason.NETWORK);
        assertThat(failureFor(new IllegalStateException("boom")).getReason())
                .isEqualTo(AiHintFailedException.Reason.API_ERROR);

        assertThat(output.getOut()).contains("AI hint call failed: battle 7, user 42, model claude-opus-5-5")
                .contains("TIMEOUT").contains("NETWORK")
                .doesNotContain(FAKE_KEY)
                .doesNotContain("player-code-marker-91f2");
    }

    private AiHintFailedException failureFor(RuntimeException thrown) {
        ClaudeAiHintClient client = client(params -> {
            throw thrown;
        });
        try {
            client.ask(QUESTION);
        } catch (AiHintFailedException e) {
            return e;
        }
        throw new AssertionError("Expected the call to fail");
    }

    private ClaudeAiHintClient client(Function<MessageCreateParams, BetaMessage> messages) {
        return new ClaudeAiHintClient(properties, messages, () -> {
        });
    }

    /** API가 보내는 모양의 답. 1200 토큰을 받고 345 토큰을 냈다. */
    private static String answer(String stopReason, String contentJson) {
        return """
                {"id": "msg_test", "type": "message", "role": "assistant", "model": "claude-opus-5-5", "content": %s,
                 "stop_reason": "%s", "stop_sequence": null, "stop_details": null, "container": null,
                 "context_management": null, "diagnostics": null,
                 "usage": {"input_tokens": 1200, "output_tokens": 345, "cache_creation_input_tokens": 0,
                           "cache_read_input_tokens": 0, "cache_creation": null, "server_tool_use": null,
                           "service_tier": "standard", "inference_geo": null, "speed": null, "iterations": null,
                           "output_tokens_details": null}}""".formatted(contentJson, stopReason);
    }

    /** SDK가 응답을 읽을 때 쓰는 JSON 매퍼로 읽는다. */
    private static BetaMessage message(String json) {
        try {
            return ObjectMappers.jsonMapper().readValue(json, BetaMessage.class);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
