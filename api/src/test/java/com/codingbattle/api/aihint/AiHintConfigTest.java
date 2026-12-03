package com.codingbattle.api.aihint;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;

/**
 * Claude 클라이언트는 app.ai-hint.enabled=true일 때만 생긴다. 꺼져 있으면 키가 있어도 만들지 않는다. 켰는데 키가 없으면 api가
 * 뜨지 않는다. 작은 컨텍스트만 띄우고 Claude는 부르지 않는다(클라이언트를 만드는 것만으로는 네트워크를 쓰지 않는다). 빌드의
 * 테스트 JVM에 셸의 키가 오지 않는다는 것도 본다.
 */
class AiHintConfigTest {

    /** 진짜 키가 아니다. 클라이언트를 만들기만 하고 부르지 않는다. */
    private static final String FAKE_KEY = "sk-ant-test-not-a-real-key-0b7e";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesOnly.class, AiHintConfig.class);

    @Test
    void offByDefaultEvenWithAKeyNoClientIsCreated() {
        runner.withPropertyValues("app.ai-hint.api-key=" + FAKE_KEY).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(AiHintClient.class);
            assertThat(context).doesNotHaveBean(ClaudeAiHintClient.class);
        });
    }

    @Test
    void turnedOnWithoutAKeyTheApiDoesNotStart() {
        runner.withPropertyValues("app.ai-hint.enabled=true", "app.ai-hint.api-key=").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("app.ai-hint.api-key is empty");
        });
    }

    /**
     * 켜고 키가 있으면 Claude 클라이언트가 생긴다. SDK는 만들 때 Jackson 2의 버전이 맞는지 검사하므로(Spring Boot가 Jackson 2를
     * 2.21로 올린다), 이 테스트가 그 검사도 지난다.
     */
    @Test
    void turnedOnWithAKeyTheClaudeClientIsTheAiClient() {
        runner.withPropertyValues("app.ai-hint.enabled=true", "app.ai-hint.api-key=" + FAKE_KEY).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(AiHintClient.class);
            assertThat(context.getBean(AiHintClient.class)).isInstanceOf(ClaudeAiHintClient.class);
        });
    }

    /**
     * 빌드의 테스트 JVM에는 셸의 Anthropic 키가 오지 않는다. api/build.gradle의 test 태스크가 환경 변수에서 그것을 빼고 넘긴다.
     * Spring은 app.ai-hint.api-key를 여러 철자의 환경 변수로 읽으므로(APP_AI_HINT_API_KEY, APP_AIHINT_APIKEY, 소문자 등), 이 JVM의
     * 환경 변수만으로는 그 설정이 묶이지 않아야 한다. 셸에 키가 있는데 빼는 일이 빠지면 여기서 실패한다. 값은 읽지도 찍지도 않는다.
     */
    @Test
    void theTestJvmGetsNoAnthropicKeyFromTheShell() {
        // 실패하면 걸린 이름만 찍는다. 다른 환경 변수의 이름까지 늘어놓지 않는다.
        List<String> passedOn = System.getenv().keySet().stream()
                .filter(List.of("ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN", "SPRING_APPLICATION_JSON")::contains)
                .toList();
        assertThat(passedOn).as("environment variables of the test JVM that can carry the key").isEmpty();
        assertThat(Binder.get(new StandardEnvironment()).bind("app.ai-hint.api-key", String.class).isBound())
                .as("app.ai-hint.api-key is bound from the environment of the test JVM")
                .isFalse();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AiHintProperties.class)
    static class PropertiesOnly {
    }
}
