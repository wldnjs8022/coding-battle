package com.codingbattle.api.battle;

import com.codingbattle.api.aihint.AiHintClient;
import com.codingbattle.api.aihint.AiHintProperties;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * AI 힌트를 지금 쓸 수 있는지와, 쓸 때 부를 클라이언트.
 *
 * <p>쓸 수 있는지는 {@link AiHintClient} 빈이 있는지로 정한다. 실제로는 app.ai-hint.enabled=true일 때만 Claude 클라이언트가
 * 생긴다(aihint.AiHintConfig). 통합 테스트는 그 설정을 끈 채 가짜 클라이언트를 넣어서 켠다. 빌드가 진짜 API를 부를 길이 없게
 * 하려는 것이다.
 *
 * <p>테스트가 "꺼져 있을 때"를 보려고 컨텍스트를 하나 더 띄우지 않도록 잠시 끄는 손잡이를 둔다({@link #turnOff}).
 * BattleFinishers#use와 같은 방식이다.
 */
@Component
public class AiHintFeature {

    private final @Nullable AiHintClient client;
    private final AiHintProperties properties;
    private volatile boolean turnedOff;

    AiHintFeature(ObjectProvider<AiHintClient> clients, AiHintProperties properties) {
        this.client = clients.getIfAvailable();
        this.properties = properties;
    }

    /** AI 힌트를 받을 수 있는지. 대결 화면의 rules.aiHintEnabled다. */
    public boolean enabled() {
        return client != null && !turnedOff;
    }

    /**
     * 부를 클라이언트. 요청을 적는 트랜잭션(BattleService#claimAiHint)이 {@link #enabled}를 확인한 뒤에만 부르므로 늘 있다.
     * 테스트의 손잡이({@link #turnOff})는 새 요청만 막는다. 이미 적은 요청은 그 뒤에 꺼도 이 클라이언트로 AI에게 묻는다.
     *
     * @throws IllegalStateException 클라이언트가 없을 때(app.ai-hint.enabled=false). 위의 확인을 건너뛴 코드의 실수다
     */
    AiHintClient client() {
        if (client == null) {
            throw new IllegalStateException("There is no AI hint client; check enabled() before asking");
        }
        return client;
    }

    /** 받는 중 표시가 이만큼 오래됐으면 버려진 것으로 본다(AI 제한 시간 + 30초, AiHintProperties#requestExpiry). */
    Duration requestExpiry() {
        return properties.requestExpiry();
    }

    /** 테스트용: AI 힌트를 끈 것처럼 한다. */
    void turnOff() {
        turnedOff = true;
    }

    /** 테스트용: 설정대로 되돌린다. */
    void useConfigured() {
        turnedOff = false;
    }
}
