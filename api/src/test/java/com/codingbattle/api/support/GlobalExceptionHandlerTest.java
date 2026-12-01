package com.codingbattle.api.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codingbattle.api.IntegrationTest;
import com.codingbattle.api.auth.JwtTokenService;
import com.codingbattle.api.user.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** 컨트롤러마다 따로 다루지 않은 Spring MVC 예외도 같은 problem+json 형식으로 나가는지 확인한다. */
@IntegrationTest
class GlobalExceptionHandlerTest {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    UserService userService;

    @Autowired
    JwtTokenService jwtTokenService;

    private String bearerToken;

    @BeforeEach
    void logIn() {
        bearerToken = "Bearer " + jwtTokenService.issue(userService.findOrCreate("method_tester")).getTokenValue();
    }

    @Test
    void unsupportedMethodIsMethodNotAllowed() throws Exception {
        mockMvc.perform(delete("/api/problems").header(HttpHeaders.AUTHORIZATION, bearerToken))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string(HttpHeaders.ALLOW, "GET"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(405))
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"))
                .andExpect(jsonPath("$.detail").value("지원하지 않는 요청 방식이에요."));
    }

    @Test
    void bodyOverOneMebibyteIsContentTooLarge() throws Exception {
        String hugeCode = "a".repeat(1024 * 1024);
        String body = "{\"problemSlug\":\"pair-sum\",\"code\":\"" + hugeCode + "\"}";

        mockMvc.perform(post("/api/submissions")
                        .header(HttpHeaders.AUTHORIZATION, bearerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().is(413))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(413))
                .andExpect(jsonPath("$.code").value("REQUEST_TOO_LARGE"))
                .andExpect(jsonPath("$.detail").value("요청이 너무 커요. 코드는 64KB까지 제출할 수 있어요."));
    }

    @Test
    void nonJsonBodyIsUnsupportedMediaType() throws Exception {
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.TEXT_PLAIN).content("nickname=jiwon"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(415))
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"))
                .andExpect(jsonPath("$.detail").value("요청 본문은 JSON으로 보내 주세요."));
    }

    @Test
    void askingForXmlIsNotAcceptable() throws Exception {
        // XML로 달라고 해도 에러 본문은 problem+json으로 나간다. 상태 코드는 Spring이 정한 406 그대로다.
        mockMvc.perform(get("/api/problems")
                        .header(HttpHeaders.AUTHORIZATION, bearerToken)
                        .accept(MediaType.APPLICATION_XML))
                .andExpect(status().isNotAcceptable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(406))
                .andExpect(jsonPath("$.code").value("NOT_ACCEPTABLE"))
                .andExpect(jsonPath("$.detail").value("응답은 JSON으로만 보낼 수 있어요."));
    }
}
