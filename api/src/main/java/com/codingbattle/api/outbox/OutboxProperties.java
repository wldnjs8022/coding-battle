package com.codingbattle.api.outbox;

import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 아웃박스 릴레이 설정 (application.yml의 app.outbox). 보내는 간격(relay-interval)은 {@link OutboxRelay}의
 * {@code @Scheduled}가 직접 읽는다.
 *
 * @param batchSize         한 번에 읽어 보내는 행 수
 * @param confirmTimeout    보낸 메시지를 RabbitMQ가 받았다고 확인(publisher confirm)해 주기를 기다리는 최대 시간. 그때까지
 *                          확인이 오지 않으면 보내지 못한 것으로 치고 다음 차례에 다시 보낸다
 * @param connectRetryDelay RabbitMQ에 연결하지 못했을 때 다시 해 보기 전에 쉬는 시간
 */
@Validated
@ConfigurationProperties("app.outbox")
public record OutboxProperties(
        @DefaultValue("100") @Positive int batchSize,
        @DefaultValue("5s") Duration confirmTimeout,
        @DefaultValue("5s") Duration connectRetryDelay) {
}
