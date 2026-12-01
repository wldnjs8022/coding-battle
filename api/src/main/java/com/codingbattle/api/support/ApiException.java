package com.codingbattle.api.support;

/**
 * 서비스나 컨트롤러에서 "이 요청은 이 에러로 끝낸다"고 알릴 때 던진다.
 * {@link GlobalExceptionHandler}가 받아서 ErrorCode에 맞는 problem+json 응답으로 바꾼다.
 */
public class ApiException extends RuntimeException {

    private final ErrorCode errorCode;

    public ApiException(ErrorCode errorCode) {
        super(errorCode.getDetail());
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
