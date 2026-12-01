package com.codingbattle.api.auth;

import com.codingbattle.api.user.UserResponse;
import java.time.Instant;

/**
 * @param token     이후 요청의 "Authorization: Bearer ..." 헤더에 넣을 JWT
 * @param expiresAt 토큰이 만료되는 시각. JSON에서는 "2026-12-01T21:00:00Z" 같은 UTC 문자열이 된다
 * @param user      로그인한 사용자
 */
public record LoginResponse(String token, Instant expiresAt, UserResponse user) {
}
