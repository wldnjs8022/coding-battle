package com.codingbattle.api.config;

import com.codingbattle.api.auth.JwtProperties;
import jakarta.servlet.DispatcherType;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

@Configuration
public class SecurityConfig {

    private static final RequestMatcher LOGIN_REQUEST =
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, "/api/auth/login");

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http, ProblemDetailAuthenticationEntryPoint authenticationEntryPoint) throws Exception {
        http
                // 브라우저가 쿠키를 자동으로 붙이는 방식이 아니라 매 요청에 토큰을 직접 싣기 때문에 CSRF 걱정이 없다.
                .csrf(csrf -> csrf.disable())
                // 서버는 로그인 상태를 저장하지 않으므로(토큰만 쓴다) 서버 쪽 로그아웃도 없다. 기본으로 생기는 /logout을 끈다.
                .logout(logout -> logout.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        // 요청이 컨트롤러에 닿기 전에 거절되면(예: 주소에 %25가 들어 있어 방화벽이 400으로 막으면) 서블릿
                        // 컨테이너가 같은 요청을 /error로 한 번 더 보낸다(ERROR 디스패치). 이때는 토큰을 다시 읽지 않으므로
                        // 여기서도 로그인을 요구하면 원래 400이던 응답이 401로 바뀌고, 웹 화면은 로그아웃된다.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(LOGIN_REQUEST).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        // WebSocket 연결을 맺는 HTTP 요청(핸드셰이크)에는 브라우저가 Authorization 헤더를 붙일 수 없다.
                        // 그래서 여기서는 토큰 없이 받고, 연결한 뒤 STOMP CONNECT 프레임의 토큰으로 사용자를 확인한다
                        // (StompAuthorizationInterceptor). 토큰이 없거나 틀리면 그 단계에서 연결을 끊는다.
                        .requestMatchers(HttpMethod.GET, "/ws").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(Customizer.withDefaults())
                        .bearerTokenResolver(bearerTokenResolver())
                        // 토큰이 있는데 틀렸을 때(위조, 만료 등)
                        .authenticationEntryPoint(authenticationEntryPoint)
                        // Spring Security 7은 RFC 9728 메타데이터 주소(GET /.well-known/oauth-protected-resource)를 토큰
                        // 없이도 볼 수 있게 스스로 연다. 끌 수는 없어서 사실과 다른 항목만 고친다. 이 앱의 토큰은 클라이언트
                        // 인증서(mTLS)에 묶여 있지 않다. 웹 클라이언트는 이 주소를 쓰지 않는다.
                        .protectedResourceMetadata(metadata -> metadata.protectedResourceMetadataCustomizer(
                                builder -> builder.tlsClientCertificateBoundAccessTokens(false))))
                // 토큰 없이 보호된 주소에 왔을 때
                .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(authenticationEntryPoint));
        return http.build();
    }

    /**
     * 로그인 요청에 딸려 온 Authorization 헤더는 읽지 않는다. 읽으면 만료된 토큰을 들고 있는 브라우저가
     * 로그인조차 못 하고 401을 받는다.
     */
    private static BearerTokenResolver bearerTokenResolver() {
        DefaultBearerTokenResolver defaultResolver = new DefaultBearerTokenResolver();
        return request -> LOGIN_REQUEST.matches(request) ? null : defaultResolver.resolve(request);
    }

    @Bean
    JwtEncoder jwtEncoder(JwtProperties jwtProperties) {
        // withSecretKey는 토큰 헤더에 kid(이 키의 SHA-256 지문, RFC 7638)를 넣는다. 키가 하나뿐이라 디코더는 kid를 보지 않는다.
        return NimbusJwtEncoder.withSecretKey(secretKey(jwtProperties))
                .algorithm(MacAlgorithm.HS256)
                .build();
    }

    @Bean
    JwtDecoder jwtDecoder(JwtProperties jwtProperties) {
        // HS256으로 서명된 토큰만 받는다. 헤더의 alg를 바꿔 치는 공격을 막으려고 알고리즘을 고정한다.
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(secretKey(jwtProperties))
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        // 기본 만료 검사는 exp가 아예 없는 토큰을 영원히 유효하다고 본다. 우리가 만든 토큰에는 늘 exp가 있으므로 없으면 거절한다.
        JwtTimestampValidator expiry = new JwtTimestampValidator();
        expiry.setAllowEmptyExpiryClaim(false);
        // 기본 검사(typ 등)는 그대로 두고, 위의 만료 검사와 발급자(iss) 확인을 더한다.
        // 같은 종류의 검사기(JwtTimestampValidator)를 넘기면 기본 것 대신 넘긴 것을 쓴다.
        decoder.setJwtValidator(JwtValidators.createDefaultWithValidators(
                List.of(expiry, new JwtIssuerValidator(jwtProperties.issuer()))));
        return decoder;
    }

    private static SecretKey secretKey(JwtProperties jwtProperties) {
        byte[] keyBytes = jwtProperties.secret().getBytes(StandardCharsets.UTF_8);
        return new SecretKeySpec(keyBytes, "HmacSHA256");
    }
}
