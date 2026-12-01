package com.codingbattle.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserRepository;
import com.codingbattle.api.user.UserService;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 보호된 주소(/api/me)가 어떤 토큰을 받아들이고 어떤 토큰을 거절하는지 확인한다.
 */
@IntegrationTest
class TokenAuthenticationTest {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    UserService userService;

    @Autowired
    UserRepository userRepository;

    @Autowired
    JwtTokenService jwtTokenService;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    JwtProperties jwtProperties;

    private User user;

    @BeforeEach
    void createUser() {
        user = userService.findOrCreate("token_tester");
    }

    @Test
    void validTokenIsAccepted() throws Exception {
        String token = jwtTokenService.issue(user).getTokenValue();

        getMe(token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(user.getId()))
                .andExpect(jsonPath("$.nickname").value("token_tester"));
    }

    @Test
    void requestWithoutTokenIsRejected() throws Exception {
        expectUnauthorized(mockMvc.perform(get("/api/me")));
    }

    @Test
    void malformedTokenIsRejected() throws Exception {
        expectUnauthorized(getMe("not-a-jwt"));
    }

    @Test
    void tamperedTokenIsRejected() throws Exception {
        User victim = userService.findOrCreate("tamper_victim");
        String token = jwtTokenService.issue(user).getTokenValue();
        String[] parts = token.split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        // 서명은 그대로 두고 subject만 실제로 있는 다른 사용자(victim)로 바꾼다. 서명 검사가 빠지면 이 토큰으로
        // victim의 정보가 200으로 나온다. 그래서 401이 나오면 서명 검사가 막은 것이다.
        String forgedPayload = payload.replace(
                "\"sub\":\"" + user.getId() + "\"", "\"sub\":\"" + victim.getId() + "\"");
        assertThat(forgedPayload).isNotEqualTo(payload);
        String forged = parts[0] + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(forgedPayload.getBytes(StandardCharsets.UTF_8))
                + "." + parts[2];

        expectUnauthorized(getMe(forged));
    }

    @Test
    void expiredTokenIsRejected() throws Exception {
        Instant issuedAt = Instant.now().minus(Duration.ofHours(13)).truncatedTo(ChronoUnit.SECONDS);
        JwtClaimsSet claims = claimsFor(user, jwtProperties.issuer())
                .issuedAt(issuedAt)
                .expiresAt(issuedAt.plus(Duration.ofHours(12)))
                .build();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();

        expectUnauthorized(getMe(token));
    }

    @Test
    void tokenWithoutExpiryIsRejected() throws Exception {
        // 서명도 iss도 맞지만 exp가 없는 토큰. 받아 주면 영원히 쓸 수 있는 토큰이 된다.
        JwtClaimsSet claims = claimsFor(user, jwtProperties.issuer())
                .issuedAt(Instant.now().truncatedTo(ChronoUnit.SECONDS))
                .build();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();

        expectUnauthorized(getMe(token));
    }

    @Test
    void tokenSignedWithAnotherSecretIsRejected() throws Exception {
        byte[] otherSecret = "another-secret-that-is-at-least-32-bytes-long".getBytes(StandardCharsets.UTF_8);
        JwtEncoder otherEncoder = NimbusJwtEncoder.withSecretKey(new SecretKeySpec(otherSecret, "HmacSHA256"))
                .algorithm(MacAlgorithm.HS256)
                .build();
        String token = otherEncoder.encode(JwtEncoderParameters.from(validClaimsFor(user, jwtProperties.issuer())))
                .getTokenValue();

        expectUnauthorized(getMe(token));
    }

    @Test
    void tokenFromAnotherIssuerIsRejected() throws Exception {
        String token = jwtEncoder.encode(JwtEncoderParameters.from(validClaimsFor(user, "someone-else")))
                .getTokenValue();

        expectUnauthorized(getMe(token));
    }

    @Test
    void tokenOfDeletedUserIsRejectedByMe() throws Exception {
        User deleted = userService.findOrCreate("deleted_user");
        String token = jwtTokenService.issue(deleted).getTokenValue();
        userRepository.delete(deleted);

        expectUnauthorized(getMe(token));
    }

    @Test
    void healthCheckIsPublic() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void unknownApiPathWithValidTokenIsNotFound() throws Exception {
        String token = jwtTokenService.issue(user).getTokenValue();

        mockMvc.perform(get("/api/no-such-thing").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.instance").value("/api/no-such-thing"));
    }

    @Test
    void unknownApiPathWithoutTokenIsUnauthorized() throws Exception {
        expectUnauthorized(mockMvc.perform(get("/api/no-such-thing")));
    }

    private ResultActions getMe(String token) throws Exception {
        return mockMvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private static void expectUnauthorized(ResultActions result) throws Exception {
        result.andExpect(status().isUnauthorized())
                // 거절한 이유나 메타데이터 주소 같은 추가 정보 없이 인증 방식만 알려 준다.
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value("Unauthorized"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.detail").value("로그인이 필요해요."));
    }

    private static JwtClaimsSet validClaimsFor(User user, String issuer) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        return claimsFor(user, issuer)
                .issuedAt(now)
                .expiresAt(now.plus(Duration.ofHours(1)))
                .build();
    }

    private static JwtClaimsSet.Builder claimsFor(User user, String issuer) {
        return JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(String.valueOf(user.getId()))
                .claim("nickname", user.getNickname());
    }
}
