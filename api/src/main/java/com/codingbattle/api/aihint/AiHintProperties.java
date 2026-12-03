package com.codingbattle.api.aihint;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * AI 힌트를 Claude에게 받는 설정 (application.yml의 app.ai-hint). 벌점은 대결 규칙이라 app.battle.ai-hint-penalty에 있다.
 *
 * <p>기본값은 꺼짐이다. 켜면 부를 때마다 돈이 들고, 참가자의 코드와 문제 본문이 Anthropic의 API로 나간다. 그래서 일부러
 * 켜야만 쓴다. 꺼져 있으면 Claude 클라이언트를 아예 만들지 않는다({@link AiHintConfig}).
 *
 * <p>맞지 않는 값이면 api가 뜨지 않는다. 켰는데 키가 비어 있어도 그렇다. 첫 요청에서야 401로 알게 되는 것보다 낫다.
 *
 * <p>키는 로그에도, 에러 문장에도 넣지 않는다. 레코드가 저절로 만드는 toString은 모든 값을 찍으므로 키를 가린 것으로 바꿔 둔다.
 * 키는 매개변수의 마지막에 두지 않는다. 값을 바인딩하다 실패하면 Spring Boot가 마지막으로 읽은 설정의 이름과 값을 알려 주는데,
 * 그것이 키가 되지 않게 하려는 것이다(Spring Boot 4.1은 생성자에서 실패하면 그 값을 지우지만, 버전에 기대지 않는다).
 *
 * @param enabled Claude로 AI 힌트를 줄지. 기본값은 false다
 * @param apiKey  Anthropic API 키. application.yml이 환경 변수 ANTHROPIC_API_KEY를 넣는다. enabled일 때만 쓴다
 * @param model   부를 모델
 * @param effort  얼마나 깊이 생각할지(low, medium, high). 모델의 기본값에 기대지 않고 늘 보낸다. xhigh와 max는 받지 않는다
 *                ({@link #EFFORTS})
 * @param timeout 한 번 부를 때 기다리는 최대 시간. 다시 시도하지 않는다(실패하면 벌점 없이 참가자가 다시 누른다)
 */
@ConfigurationProperties("app.ai-hint")
public record AiHintProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String apiKey,
        @DefaultValue("claude-opus-5-5") String model,
        @DefaultValue("medium") String effort,
        @DefaultValue("60s") Duration timeout) {

    /**
     * 보낼 수 있는 effort 값. 모델은 xhigh와 max도 받지만 여기서는 받지 않는다. 짧은 힌트 하나에는 쓸모가 없고, 그 단계에서는
     * 생각이 길어져 max_tokens(ClaudeAiHintClient.MAX_TOKENS, 16,000)에 걸리기 쉽다. 걸리면 끊긴 답이라 쓰지 못하고(503)
     * 쓴 토큰 값만 낸다. 제한 시간(기본 60초)도 넘기기 쉽다. 둘을 늘리려면 스트리밍으로 받아야 해서 이 기능의 크기에 맞지 않는다.
     */
    public static final List<String> EFFORTS = List.of("low", "medium", "high");

    /** timeout의 상한. 받는 중 표시가 timeout + {@link #ORPHAN_GRACE}까지 남을 수 있어서, 너무 길면 그동안 다시 누를 수 없다. */
    static final Duration MAX_TIMEOUT = Duration.ofMinutes(10);

    /**
     * 받는 중 표시를 버려진 것으로 보기까지 timeout에 더하는 여유. AI를 기다리던 api가 죽으면 표시를 비울 쪽이 없다. timeout이
     * 지나면 그 요청은 이미 실패했어야 하지만, 실패를 적는 트랜잭션이 잠금을 기다리는 시간까지 넉넉히 둔다.
     */
    static final Duration ORPHAN_GRACE = Duration.ofSeconds(30);

    public AiHintProperties {
        apiKey = apiKey == null ? "" : apiKey.strip();
        if (enabled && apiKey.isEmpty()) {
            throw new IllegalArgumentException("app.ai-hint.enabled is true but app.ai-hint.api-key is empty. "
                    + "Set the ANTHROPIC_API_KEY environment variable, or turn the AI hint off (app.ai-hint.enabled=false).");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("app.ai-hint.model must not be empty");
        }
        model = model.strip();
        effort = effort == null ? "" : effort.strip().toLowerCase(Locale.ROOT);
        if (!EFFORTS.contains(effort)) {
            throw new IllegalArgumentException("app.ai-hint.effort must be one of " + EFFORTS + ", got '" + effort + "'");
        }
        if (timeout == null || timeout.isNegative() || timeout.isZero() || timeout.compareTo(MAX_TIMEOUT) > 0) {
            throw new IllegalArgumentException(
                    "app.ai-hint.timeout must be above zero and at most " + MAX_TIMEOUT + ", got " + timeout);
        }
    }

    /**
     * 받는 중 표시가 이만큼 오래됐으면 버려진 것으로 보고 다음 요청이 덮어쓴다(timeout + 30초). 그 전에는 같은 사람의 다음
     * 요청을 AI_HINT_PENDING으로 거절한다.
     */
    public Duration requestExpiry() {
        return timeout.plus(ORPHAN_GRACE);
    }

    /** 키는 가린다. 설정이 로그나 에러 문장에 찍혀도 키가 새지 않게 한다. */
    @Override
    public String toString() {
        return "AiHintProperties[enabled=" + enabled + ", apiKey=" + (apiKey.isEmpty() ? "(empty)" : "(set)")
                + ", model=" + model + ", effort=" + effort + ", timeout=" + timeout + "]";
    }
}
