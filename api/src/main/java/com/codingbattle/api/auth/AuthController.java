package com.codingbattle.api.auth;

import com.codingbattle.api.user.User;
import com.codingbattle.api.user.UserResponse;
import com.codingbattle.api.user.UserService;
import jakarta.validation.Valid;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final UserService userService;
    private final JwtTokenService jwtTokenService;

    public AuthController(UserService userService, JwtTokenService jwtTokenService) {
        this.userService = userService;
        this.jwtTokenService = jwtTokenService;
    }

    /** 처음 보는 닉네임이면 사용자를 만들고, 이미 있으면 그 사용자로 로그인한다. */
    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        User user = userService.findOrCreate(request.nickname());
        Jwt token = jwtTokenService.issue(user);
        return new LoginResponse(token.getTokenValue(), token.getExpiresAt(), UserResponse.from(user));
    }
}
