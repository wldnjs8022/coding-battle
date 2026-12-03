package com.codingbattle.api.aihint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** AI 힌트 설정(app.ai-hint.*)의 검사. 맞지 않는 값이면 api가 뜨지 않는다. 키는 어디에도 찍히지 않아야 한다. */
class AiHintPropertiesTest {

    /** 진짜 키가 아니다. 이 글자가 에러 문장이나 toString에 나오는지만 본다. */
    private static final String FAKE_KEY = "sk-ant-test-not-a-real-key-7f3a9c";

    @Test
    void withNothingConfiguredTheAiHintIsOffAndUsesOpusAtMediumEffort() {
        AiHintProperties properties = bind(Map.of());

        assertThat(properties.enabled()).isFalse();
        assertThat(properties.apiKey()).isEmpty();
        assertThat(properties.model()).isEqualTo("claude-opus-5-5");
        assertThat(properties.effort()).isEqualTo("medium");
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(60));
        // 받는 중 표시가 버려진 것으로 보이기까지: 제한 시간 + 30초.
        assertThat(properties.requestExpiry()).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    void turningItOnWithoutAKeyStopsTheApiWithAClearMessage() {
        assertThatThrownBy(() -> bind(Map.of("app.ai-hint.enabled", "true", "app.ai-hint.api-key", "  ")))
                .isInstanceOf(BindException.class)
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("app.ai-hint.api-key is empty")
                .hasMessageContaining("ANTHROPIC_API_KEY");
    }

    /**
     * effort는 low, medium, high만 받는다. xhigh와 max는 모델이 받아도 여기서는 막는다. 생각이 길어져 max_tokens(16,000)에 걸리면
     * 값만 내고 실패하고, 짧은 힌트 하나에는 쓸모가 없다(AiHintProperties.EFFORTS).
     */
    @Test
    void effortAndTimeoutAreChecked() {
        assertThat(bind(Map.of("app.ai-hint.effort", " HIGH ")).effort()).isEqualTo("high");
        assertThat(bind(Map.of("app.ai-hint.effort", "low")).effort()).isEqualTo("low");
        for (String tooDeep : new String[] {"xhigh", "max"}) {
            assertThatThrownBy(() -> bind(Map.of("app.ai-hint.effort", tooDeep)))
                    .rootCause().hasMessageContaining("app.ai-hint.effort must be one of [low, medium, high]");
        }
        assertThatThrownBy(() -> bind(Map.of("app.ai-hint.effort", "extreme")))
                .rootCause().hasMessageContaining("app.ai-hint.effort");
        assertThatThrownBy(() -> bind(Map.of("app.ai-hint.timeout", "0s")))
                .rootCause().hasMessageContaining("app.ai-hint.timeout");
        assertThatThrownBy(() -> bind(Map.of("app.ai-hint.timeout", "11m")))
                .rootCause().hasMessageContaining("app.ai-hint.timeout");
        assertThatThrownBy(() -> bind(Map.of("app.ai-hint.model", " ")))
                .rootCause().hasMessageContaining("app.ai-hint.model");
    }

    /** 키는 toString에도, 설정이 틀렸을 때 Spring Boot가 내는 에러에도 나오지 않는다. */
    @Test
    void theKeyIsNeverPrinted() {
        AiHintProperties properties = bind(Map.of("app.ai-hint.enabled", "true", "app.ai-hint.api-key", FAKE_KEY));
        assertThat(properties.apiKey()).isEqualTo(FAKE_KEY);
        assertThat(properties.toString()).doesNotContain(FAKE_KEY).contains("apiKey=(set)");

        // 키가 들어 있는 채로 다른 값이 틀렸다. 바인딩 에러가 알려 주는 설정 이름과 값, 원인의 메시지 어디에도 키가 없다.
        BindException failure = catchBindException(Map.of(
                "app.ai-hint.enabled", "true", "app.ai-hint.api-key", FAKE_KEY, "app.ai-hint.effort", "extreme"));
        assertThat(failure.getProperty() == null ? "" : String.valueOf(failure.getProperty().getValue()))
                .doesNotContain(FAKE_KEY);
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            assertThat(String.valueOf(cause.getMessage())).doesNotContain(FAKE_KEY);
        }
    }

    private static BindException catchBindException(Map<String, String> values) {
        try {
            bind(values);
        } catch (BindException e) {
            return e;
        }
        throw new AssertionError("Expected the binding to fail");
    }

    /** Spring Boot가 application.yml을 읽을 때와 같은 방법(생성자 바인딩, @DefaultValue)으로 만든다. */
    private static AiHintProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values)).bindOrCreate("app.ai-hint", AiHintProperties.class);
    }
}
