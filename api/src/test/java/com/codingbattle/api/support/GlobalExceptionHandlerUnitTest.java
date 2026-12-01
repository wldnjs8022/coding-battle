package com.codingbattle.api.support;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 실제 앱에서는 일부러 일으키기 어려운 예외를 GlobalExceptionHandler가 어떻게 바꾸는지 본다.
 * Spring 컨텍스트와 DB 없이, 예외를 던지는 테스트용 컨트롤러와 GlobalExceptionHandler만 붙인다.
 */
class GlobalExceptionHandlerUnitTest {

    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new ThrowingController())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void unexpectedExceptionBecomesInternalErrorWithoutItsMessage() throws Exception {
        mockMvc.perform(get("/test/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.detail").value("서버에 문제가 생겼어요. 잠시 후 다시 시도해 주세요."))
                // 예외 메시지에는 내부 사정이 들어 있을 수 있으므로 응답에 나가면 안 된다.
                .andExpect(content().string(not(containsString("secret internal detail"))));
    }

    @Test
    void statusWithoutItsOwnErrorCodeIsKept() throws Exception {
        // ErrorCode에 409가 따로 없어도 상태 코드를 400으로 바꾸지 않는다. 본문 모양(code, detail)만 맞춘다.
        mockMvc.perform(get("/test/conflict"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.title").value("Conflict"))
                .andExpect(jsonPath("$.code").isString())
                .andExpect(jsonPath("$.detail").isString());
    }

    // 테스트 클래스 안에 둔 클래스라서 다른 통합 테스트의 Spring 컨텍스트에는 등록되지 않는다.
    @RestController
    static class ThrowingController {

        @GetMapping("/test/unexpected")
        String unexpected() {
            throw new IllegalStateException("secret internal detail");
        }

        @GetMapping("/test/conflict")
        String conflict() {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
    }
}
