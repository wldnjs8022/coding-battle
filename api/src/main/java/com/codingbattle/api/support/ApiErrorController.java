package com.codingbattle.api.support;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 서블릿 컨테이너가 /error로 다시 보낸 요청에 problem+json으로 답한다. Spring Boot의 기본 구현(BasicErrorController)을 대신한다.
 *
 * <p>요청이 컨트롤러에 닿기 전에 실패하면(예: 주소에 %25나 //가 들어 있어 Spring Security 방화벽이 400으로 막으면)
 * {@link GlobalExceptionHandler}가 받지 못한다. 대신 컨테이너가 원래 상태 코드를 담아 같은 요청을 /error로 한 번 더
 * 보낸다. 이 응답도 다른 에러와 같은 모양(code, 한국어 detail, 원래 요청 경로를 담은 instance)으로 맞춘다.
 */
@RestController
public class ApiErrorController implements ErrorController {

    @RequestMapping("/error")
    public ResponseEntity<ProblemDetail> error(HttpServletRequest request) {
        HttpStatusCode status = statusOf(request);
        ProblemDetail body = ErrorCode.problemDetailFor(status);
        // 이 요청의 경로는 /error라서, 사용자가 실제로 보낸 경로를 instance에 적는다.
        Object originalPath = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
        if (originalPath != null) {
            body.setInstance(URI.create(originalPath.toString()));
        }
        return ResponseEntity.status(status).body(body);
    }

    /** 주소창에 /error를 직접 친 경우처럼 컨테이너가 보낸 요청이 아니면 상태 코드가 없다. 이때는 없는 주소로 본다. */
    private static HttpStatusCode statusOf(HttpServletRequest request) {
        Object statusCode = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        return statusCode instanceof Integer code ? HttpStatusCode.valueOf(code) : HttpStatus.NOT_FOUND;
    }
}
