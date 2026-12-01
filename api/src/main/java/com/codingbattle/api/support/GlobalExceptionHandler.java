package com.codingbattle.api.support;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 컨트롤러에서 나온 예외를 모두 RFC 9457 problem+json 응답으로 바꾼다.
 *
 * <p>Spring MVC가 던지는 예외(검증 실패, 잘못된 JSON, 없는 주소 등)는 부모 클래스가 이미 처리하므로,
 * 여기서는 detail을 한국어로 바꾸고 "code"를 붙이는 일만 한다. 컨트롤러에 오기 전에 끝나는 에러는 다른 곳에서
 * 같은 모양으로 쓴다. 인증 실패(401)는 {@code config.ProblemDetailAuthenticationEntryPoint}가, 서블릿 컨테이너가
 * 거절한 요청(예: 방화벽의 400)은 {@link ApiErrorController}가 맡는다.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Object> handleApiException(ApiException ex, WebRequest request) {
        ErrorCode errorCode = ex.getErrorCode();
        HttpHeaders headers = new HttpHeaders();
        if (errorCode.getStatus() == HttpStatus.UNAUTHORIZED) {
            // 401 응답에는 어떤 방식으로 인증해야 하는지 알려 주는 헤더가 있어야 한다(RFC 9110).
            // 필터에서 보내는 401(ProblemDetailAuthenticationEntryPoint)과 같은 값이다.
            headers.set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        return handleExceptionInternal(ex, errorCode.toProblemDetail(), headers, errorCode.getStatus(), request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> handleUnexpectedException(Exception ex, WebRequest request) {
        log.error("Unhandled exception", ex);
        ErrorCode errorCode = ErrorCode.INTERNAL_ERROR;
        return handleExceptionInternal(ex, errorCode.toProblemDetail(), new HttpHeaders(), errorCode.getStatus(), request);
    }

    /** {@code @Valid}로 검사한 요청 본문이 규칙에 맞지 않을 때. 첫 번째 필드의 검증 메시지를 detail로 쓴다. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(ErrorCode.INVALID_REQUEST.getDetail());
        return handleExceptionInternal(ex, ErrorCode.INVALID_REQUEST.toProblemDetail(detail), headers, status, request);
    }

    /** 본문이 없거나 JSON 문법이 틀렸을 때. */
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return handleExceptionInternal(ex, ErrorCode.INVALID_REQUEST.toProblemDetail(), headers, status, request);
    }

    /** 매핑된 컨트롤러가 없는 주소. */
    @Override
    protected ResponseEntity<Object> handleNoResourceFoundException(
            NoResourceFoundException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return handleExceptionInternal(ex, ErrorCode.NOT_FOUND.toProblemDetail(), headers, status, request);
    }

    /**
     * 모든 응답이 이 메서드를 지난다. 위에서 따로 다루지 않은 Spring MVC 예외(405, 406, 415 등)는 본문에 "code"가
     * 없으므로, 상태 코드에 맞는 본문으로 바꿔서 모든 에러 응답의 모양을 똑같이 맞춘다. 상태 코드는 Spring이 정한 그대로 둔다.
     */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, @Nullable Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        if (body instanceof ProblemDetail problemDetail && hasCode(problemDetail)) {
            return super.handleExceptionInternal(ex, body, headers, statusCode, request);
        }
        return super.handleExceptionInternal(ex, ErrorCode.problemDetailFor(statusCode), headers, statusCode, request);
    }

    private static boolean hasCode(ProblemDetail problemDetail) {
        return problemDetail.getProperties() != null && problemDetail.getProperties().containsKey("code");
    }
}
