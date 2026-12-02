package com.codingbattle.api.support;

import java.util.Map;

/**
 * 서비스나 컨트롤러에서 "이 요청은 이 에러로 끝낸다"고 알릴 때 던진다.
 * {@link GlobalExceptionHandler}가 받아서 ErrorCode에 맞는 problem+json 응답으로 바꾼다.
 */
public class ApiException extends RuntimeException {

    private final ErrorCode errorCode;
    private final Map<String, Object> properties;

    public ApiException(ErrorCode errorCode) {
        this(errorCode, errorCode.getDetail());
    }

    /** ErrorCode의 기본 문장 대신 상황에 맞는 detail을 보낼 때. detail은 화면에 그대로 보여 줘도 되는 문장이어야 한다. */
    public ApiException(ErrorCode errorCode, String detail) {
        this(errorCode, detail, Map.of());
    }

    /**
     * 응답 본문에 code 말고도 덧붙일 값이 있을 때. 예를 들어 ALREADY_IN_BATTLE은 이미 참여 중인 대결의 번호(battleId)를
     * 실어 보내서, 화면이 그 대결로 가는 링크를 보여 줄 수 있게 한다.
     *
     * @param properties 응답 본문의 최상위에 그대로 들어가는 이름과 값
     */
    public ApiException(ErrorCode errorCode, Map<String, Object> properties) {
        this(errorCode, errorCode.getDetail(), properties);
    }

    private ApiException(ErrorCode errorCode, String detail, Map<String, Object> properties) {
        super(detail);
        this.errorCode = errorCode;
        this.properties = Map.copyOf(properties);
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    /** 응답 본문의 detail. */
    public String getDetail() {
        return getMessage();
    }

    /** 응답 본문에 덧붙일 값. 없으면 빈 맵이다. */
    public Map<String, Object> getProperties() {
        return properties;
    }
}
