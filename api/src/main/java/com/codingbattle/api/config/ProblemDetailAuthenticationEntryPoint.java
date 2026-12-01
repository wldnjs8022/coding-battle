package com.codingbattle.api.config;

import com.codingbattle.api.support.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 인증이 안 된 요청(토큰이 없거나, 형식이 틀렸거나, 위조됐거나, 만료됐을 때)에 401 problem+json을 쓴다.
 *
 * <p>인증은 컨트롤러에 닿기 전에 Spring Security 필터에서 끝나기 때문에 {@code GlobalExceptionHandler}가
 * 이 경우를 받지 못한다. 그래서 응답을 여기서 직접 쓴다.
 */
@Component
public class ProblemDetailAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final JsonMapper jsonMapper;

    public ProblemDetailAuthenticationEntryPoint(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException authException) throws IOException {
        ErrorCode errorCode = ErrorCode.UNAUTHORIZED;
        ProblemDetail body = errorCode.toProblemDetail();
        body.setInstance(URI.create(request.getRequestURI()));

        response.setStatus(errorCode.getStatus().value());
        // 401 응답에는 어떤 방식으로 인증해야 하는지 알려 주는 헤더가 있어야 한다(RFC 9110).
        // Spring Security의 기본 구현(BearerTokenAuthenticationEntryPoint)은 여기에 토큰을 거절한 자세한 이유와
        // 메타데이터 주소(resource_metadata)까지 넣는다. 웹 클라이언트는 쓰지 않으므로 가장 단순한 형태만 보낸다.
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        jsonMapper.writeValue(response.getOutputStream(), body);
    }
}
