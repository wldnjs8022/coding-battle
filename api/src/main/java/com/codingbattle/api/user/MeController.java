package com.codingbattle.api.user;

import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MeController {

    private final UserRepository userRepository;

    public MeController(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    /** 토큰의 subject(사용자 id)로 지금 로그인한 사용자를 돌려준다. */
    @GetMapping("/api/me")
    public UserResponse me(@AuthenticationPrincipal Jwt jwt) {
        long userId = Long.parseLong(jwt.getSubject());
        // 서명이 맞는 토큰이라도 그사이 DB를 초기화했다면 사용자가 없다. 이때는 다시 로그인하게 한다.
        return userRepository.findById(userId)
                .map(UserResponse::from)
                .orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
    }
}
