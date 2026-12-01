package com.codingbattle.api.support;

/**
 * 서비스나 컨트롤러에서 "이 요청은 이 에러로 끝낸다"고 알릴 때 던진다.
 * {@link GlobalExceptionHandler}가 받아서 ErrorCode에 맞는 problem+json 응답으로 바꾼다.
 */
public class ApiException extends RuntimeException {

    private final ErrorCode errorCode;

    public ApiException(ErrorCode errorCode) {
        this(errorCode, errorCode.getDetail());
    }

    /** ErrorCode의 기본 문장 대신 상황에 맞는 detail을 보낼 때. detail은 화면에 그대로 보여 줘도 되는 문장이어야 한다. */
    public ApiException(ErrorCode errorCode, String detail) {
        super(detail);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    /** 응답 본문의 detail. */
    public String getDetail() {
        return getMessage();
    }
}
