package com.codingbattle.api.submission;

import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/submissions")
public class SubmissionController {

    private final SubmissionService submissionService;

    public SubmissionController(SubmissionService submissionService) {
        this.submissionService = submissionService;
    }

    /**
     * 연습 제출. 채점은 따로 돌기 때문에 결과를 기다리지 않고, "받았다"는 뜻의 202와 결과를 볼 주소(Location)를 바로 준다.
     */
    @PostMapping
    public ResponseEntity<SubmitResponse> submit(
            @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody SubmitRequest request) {
        SubmitResponse response = submissionService.submit(userIdOf(jwt), request);
        return ResponseEntity.accepted()
                .location(URI.create("/api/submissions/" + response.id()))
                .body(response);
    }

    @GetMapping("/{id}")
    public SubmissionDetailResponse detail(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return submissionService.get(userIdOf(jwt), parseId(id));
    }

    @GetMapping
    public List<SubmissionSummaryResponse> list(
            @AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) String problemSlug) {
        // 필수 파라미터로 두면 빠졌을 때 Spring의 일반 문장("요청 형식이 올바르지 않아요.")이 나간다. 무엇이 빠졌는지 알려 주려고 직접 검사한다.
        if (problemSlug == null || problemSlug.isBlank()) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, SubmitRequest.PROBLEM_SLUG_REQUIRED);
        }
        return submissionService.list(userIdOf(jwt), problemSlug);
    }

    /** 토큰의 subject는 사용자 id다(JwtTokenService). */
    private static long userIdOf(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }

    /** 숫자가 아닌 id(예: /api/submissions/abc)는 400이 아니라 "그런 제출은 없다"(404)로 답한다. */
    private static long parseId(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw new ApiException(ErrorCode.SUBMISSION_NOT_FOUND);
        }
    }
}
