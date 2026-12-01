package com.codingbattle.api.auth;

import com.codingbattle.api.user.User;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

@Service
public class JwtTokenService {

    private final JwtEncoder jwtEncoder;
    private final JwtProperties jwtProperties;

    public JwtTokenService(JwtEncoder jwtEncoder, JwtProperties jwtProperties) {
        this.jwtEncoder = jwtEncoder;
        this.jwtProperties = jwtProperties;
    }

    /**
     * 사용자의 액세스 토큰을 만든다. subject는 사용자 id이고, nickname은 화면에 보여 주기 위한 값이다.
     * 서명 알고리즘(HS256)과 키는 {@code SecurityConfig}의 JwtEncoder가 정한다.
     */
    public Jwt issue(User user) {
        // JWT의 iat, exp는 초 단위다. 응답의 expiresAt과 토큰의 exp를 똑같이 맞추려고 초 아래를 버린다.
        Instant issuedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(jwtProperties.issuer())
                .subject(String.valueOf(user.getId()))
                .issuedAt(issuedAt)
                .expiresAt(issuedAt.plus(jwtProperties.ttl()))
                .claim("nickname", user.getNickname())
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(claims));
    }
}
