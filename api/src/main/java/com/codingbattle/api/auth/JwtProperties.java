package com.codingbattle.api.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * JWT 설정 (application.yml의 app.jwt).
 *
 * @param secret HS256 서명 키. 256비트(32바이트)보다 짧으면 HS256에 쓸 수 없어서 시작할 때 막는다
 * @param issuer 토큰의 iss. 검증할 때도 이 값인지 확인한다
 * @param ttl    토큰 유효 기간
 */
@Validated
@ConfigurationProperties("app.jwt")
public record JwtProperties(
        String secret,
        @NotBlank String issuer,
        @NotNull Duration ttl) {

    public JwtProperties {
        // @Size 같은 검증 애너테이션이 실패하면 Spring Boot가 시작 실패 메시지에 설정값을 그대로 찍는다.
        // 비밀 키가 로그에 남지 않도록 값을 보여 주지 않는 메시지로 직접 검사한다.
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalArgumentException("app.jwt.secret must be at least 32 bytes for HS256");
        }
    }
}
