package com.codingbattle.api.aihint;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Claude로 AI 힌트를 주는 클라이언트. app.ai-hint.enabled=true일 때만 만든다. 꺼져 있으면(기본값) Anthropic 클라이언트를 아예
 * 만들지 않아서, 키가 환경 변수에 있어도 api는 Anthropic에 연결하지 않는다.
 *
 * <p>AI 힌트를 쓸 수 있는지는 {@link AiHintClient} 빈이 있는지로 정한다(battle.AiHintFeature). 실제로는 이 설정이 만드는
 * Claude 클라이언트뿐이고, 통합 테스트는 이 설정을 끈 채 가짜 클라이언트를 넣는다. 그래서 빌드는 Claude를 부르지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("app.ai-hint.enabled")
public class AiHintConfig {

    /** api가 내려갈 때 SDK의 연결과 스레드를 닫는다(close). */
    @Bean(destroyMethod = "close")
    ClaudeAiHintClient claudeAiHintClient(AiHintProperties properties) {
        return ClaudeAiHintClient.connect(properties);
    }
}
