package com.codingbattle.api.config;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;

/** Spring Security가 기본으로 여는 주소 중 우리가 끄거나 고친 것을 확인한다. */
@IntegrationTest
class SecurityConfigTest {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    UserService userService;

    @Autowired
    JwtTokenService jwtTokenService;

    @Test
    void thereIsNoLogoutEndpoint() throws Exception {
        String token = jwtTokenService.issue(userService.findOrCreate("security_tester")).getTokenValue();

        // 기본 설정이면 /logout이 /login?logout으로 302 리다이렉트한다. 끈 뒤에는 그냥 없는 주소다.
        mockMvc.perform(get("/logout").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void protectedResourceMetadataDoesNotClaimCertificateBoundTokens() throws Exception {
        // Spring Security 7이 스스로 여는 RFC 9728 주소다. 끌 수 없으므로 내용이 사실과 맞는지만 본다.
        mockMvc.perform(get("/.well-known/oauth-protected-resource"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bearer_methods_supported[0]").value("header"))
                .andExpect(jsonPath("$.tls_client_certificate_bound_access_tokens").value(false));
    }
}
