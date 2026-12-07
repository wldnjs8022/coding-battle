package com.codingbattle.api.support;

import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

/**
 * 에러 응답의 종류. 이름이 그대로 응답 본문의 "code"가 되고, detail은 화면에 그대로 보여 줘도 되는 문장이다.
 *
 * <p>여기서 {@link ProblemDetail}은 Spring이 제공하는 RFC 9457 에러 본문 클래스다. 코딩 문제를 뜻하는
 * {@code problem.Problem}, {@code problem.ProblemDetailResponse}와는 관계없다.
 */
public enum ErrorCode {

    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "요청 형식이 올바르지 않아요."),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "로그인이 필요해요."),
    NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 주소를 찾을 수 없어요."),
    PROBLEM_NOT_FOUND(HttpStatus.NOT_FOUND, "문제를 찾을 수 없어요."),
    SUBMISSION_NOT_FOUND(HttpStatus.NOT_FOUND, "제출을 찾을 수 없어요."),
    // 대결. 참가자가 아닌 사람에게는 그 대결이 있어도 404로 답해서, 그 번호의 대결이 있는지조차 알려 주지 않는다.
    BATTLE_NOT_FOUND(HttpStatus.NOT_FOUND, "대결을 찾을 수 없어요."),
    INVITE_CODE_NOT_FOUND(HttpStatus.NOT_FOUND, "초대 코드에 맞는 방이 없어요."),
    BATTLE_FULL(HttpStatus.CONFLICT, "방이 가득 찼어요."),
    BATTLE_ALREADY_STARTED(HttpStatus.CONFLICT, "이미 시작했거나 끝난 대결이에요."),
    // 한 사람은 끝나지 않은 대결에 하나만 들어갈 수 있다. 응답에 그 대결의 번호(battleId)를 함께 실어 보낸다.
    ALREADY_IN_BATTLE(HttpStatus.CONFLICT, "이미 참여 중인 대결이 있어요."),
    BATTLE_NOT_STARTED(HttpStatus.CONFLICT, "아직 대결이 시작되지 않았어요."),
    BATTLE_OVER(HttpStatus.CONFLICT, "대결이 끝났어요."),
    ALREADY_SOLVED(HttpStatus.CONFLICT, "이미 맞혔어요."),
    NO_MORE_HINTS(HttpStatus.CONFLICT, "더 열 힌트가 없어요."),
    // 끝내기 방법이 낙관적 락(app.battle.finish-strategy: OPTIMISTIC)일 때, 기권이 같은 대결의 다른 쓰기와 계속 부딪혀 정한
    // 횟수만큼 해 보고도 끝내지 못했다. 대결은 그대로이니 다시 누르면 된다.
    BATTLE_BUSY(HttpStatus.CONFLICT, "다른 요청과 겹쳐서 처리하지 못했어요. 다시 시도해 주세요."),
    // 5단계: AI 힌트(POST /api/battles/{id}/ai-hint). 꺼져 있다(app.ai-hint.enabled=false).
    AI_HINT_DISABLED(HttpStatus.CONFLICT, "AI 힌트를 쓸 수 없어요."),
    // AI 힌트는 문제의 글 힌트(1, 2단계)를 모두 연 뒤에 받는다. 힌트가 하나뿐인 문제도 있을 수 있어서 "두 개"라고 하지 않는다.
    AI_HINT_NOT_YET(HttpStatus.CONFLICT, "앞 단계 힌트를 모두 먼저 열어야 해요."),
    // 같은 사람의 AI 힌트 요청이 이미 답을 기다리고 있다. 그 답이 오면 화면에 보인다.
    AI_HINT_PENDING(HttpStatus.CONFLICT, "AI 힌트를 받고 있어요. 잠시 기다려 주세요."),
    // AI가 제한 시간 안에 답하지 않았거나, 에러로 답했거나, 거절했거나, 쓸 수 없는 답(코드뿐인 답 등)을 줬다. 아무것도 적지
    // 않았으므로 벌점도 없다. 서버 쪽(AI) 사정이라 503이고, 다시 누르면 된다.
    AI_HINT_FAILED(HttpStatus.SERVICE_UNAVAILABLE, "AI 힌트를 받지 못했어요. 벌점은 매기지 않았어요. 다시 시도해 주세요."),
    // 연습 화면의 글 힌트(GET /api/problems/{slug}/hints/{level}). 연습 문제는 대결과 같은 문제라서, 끝나지 않은 대결의
    // 참가자가 연습 화면에서 벌점 없이 힌트를 읽으면 대결의 힌트 벌점을 피해 간다. 그래서 그동안은 어느 문제의 힌트도 주지
    // 않는다. 대결의 문제만 막으면 어느 문제가 막혔는지로 기다리는 방(WAITING)이 쓸 문제가 드러난다(대기 화면은 문제를
    // 보여 주지 않는다). ALREADY_IN_BATTLE처럼 그 대결의 번호(battleId)를 함께 실어 보내서, 화면이 그 대결로 가는 링크를
    // 보여 줄 수 있게 한다.
    PRACTICE_HINTS_LOCKED(HttpStatus.CONFLICT, "대결에 참여하는 동안에는 연습 힌트를 볼 수 없어요. 대결이 끝나면 볼 수 있어요."),
    // 그 문제에 그 단계의 힌트가 없다. 단계는 1부터이고, 문제마다 힌트는 0~2개다(ProblemDetailResponse의 hintCount).
    HINT_NOT_FOUND(HttpStatus.NOT_FOUND, "힌트를 찾을 수 없어요."),
    // 연습 제출(POST /api/submissions). 연습 문제는 대결과 같은 문제라서, 끝나지 않은 대결의 참가자가 코드를 연습 화면에서
    // 먼저 내 보고 맞은 코드만 대결에 내면 대결의 틀린 제출 벌점을 피해 간다. 그래서 그동안은 어느 문제에도 연습 제출을 받지
    // 않는다. 대결의 문제만이 아니라 모든 문제를 막는 것은 PRACTICE_HINTS_LOCKED와 같다. 그래야 연습 화면의 규칙이 하나이고,
    // 대결의 문제만 막으면 어느 문제가 막혔는지로 기다리는 방(WAITING)이 쓸 문제가 드러난다(대기 화면은 문제를 보여 주지
    // 않는다). ALREADY_IN_BATTLE처럼 그 대결의 번호(battleId)를 함께 실어 보내서, 화면이 그 대결로 가는 링크를 보여 줄 수
    // 있게 한다.
    PRACTICE_SUBMISSIONS_LOCKED(HttpStatus.CONFLICT, "대결에 참여하는 동안에는 연습 화면에서 제출할 수 없어요. 대결이 끝나면 낼 수 있어요."),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "지원하지 않는 요청 방식이에요."),
    NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "응답은 JSON으로만 보낼 수 있어요."),
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "요청 본문은 JSON으로 보내 주세요."),
    // 코드를 아주 많이 붙여 넣은 제출이 사실상 유일한 경우라서 제출 한도를 함께 알려 준다.
    REQUEST_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "요청이 너무 커요. 코드는 64KB까지 제출할 수 있어요."),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버에 문제가 생겼어요. 잠시 후 다시 시도해 주세요.");

    private static final URI ABOUT_BLANK = URI.create("about:blank");

    private final HttpStatus status;
    private final String detail;

    ErrorCode(HttpStatus status, String detail) {
        this.status = status;
        this.detail = detail;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getDetail() {
        return detail;
    }

    /**
     * RFC 9457 형식의 응답 본문. type, title, status, detail에 "code"를 더한다.
     * instance(요청 경로)는 응답을 쓸 때 채운다. 컨트롤러 쪽은 Spring MVC가 알아서 채운다.
     */
    public ProblemDetail toProblemDetail() {
        return toProblemDetail(detail);
    }

    /** 기본 문장 대신 상황에 맞는 detail을 쓸 때. */
    public ProblemDetail toProblemDetail(String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        // Spring 7은 type을 비워 두면 JSON에서 아예 뺀다. 모든 에러 응답이 같은 필드를 갖도록
        // RFC 9457의 기본값인 about:blank를 직접 적는다. 이때 title은 상태 코드의 이름(예: "Not Found")이다.
        body.setType(ABOUT_BLANK);
        body.setProperty("code", name());
        return body;
    }

    /**
     * 우리 코드가 아니라 Spring MVC나 서블릿 컨테이너가 상태 코드만 정한 에러(405, 406, 방화벽의 400 등)의 본문.
     * 그 상태에 맞는 ErrorCode의 detail과 code를 쓰고, 상태 코드는 받은 그대로 둔다.
     */
    public static ProblemDetail problemDetailFor(HttpStatusCode status) {
        ErrorCode errorCode = switch (status.value()) {
            case 400 -> INVALID_REQUEST;
            case 401 -> UNAUTHORIZED;
            case 404 -> NOT_FOUND;
            case 405 -> METHOD_NOT_ALLOWED;
            case 406 -> NOT_ACCEPTABLE;
            case 413 -> REQUEST_TOO_LARGE;
            case 415 -> UNSUPPORTED_MEDIA_TYPE;
            // 따로 정하지 않은 상태(예: 409)는 같은 종류(4xx, 5xx)의 일반적인 문장을 빌려 쓴다.
            default -> status.is5xxServerError() ? INTERNAL_ERROR : INVALID_REQUEST;
        };
        ProblemDetail body = errorCode.toProblemDetail();
        // 빌려 쓴 ErrorCode의 상태가 달라도(예: 409인데 INVALID_REQUEST는 400) 응답의 상태 코드는 바꾸지 않는다.
        body.setStatus(status.value());
        return body;
    }
}
