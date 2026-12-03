package com.codingbattle.api.battle;

import com.codingbattle.api.submission.SubmitResponse;
import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 1:1 대결 API. 상태를 바꾸는 요청은 모두 여기로 온다. WebSocket(STOMP)은 서버가 소식을 알리는 데만 쓰고, 브라우저에서
 * 서버로는 아무것도 받지 않는다.
 */
@RestController
@RequestMapping("/api/battles")
public class BattleController {

    private final BattleService battleService;
    private final AiHintService aiHintService;

    public BattleController(BattleService battleService, AiHintService aiHintService) {
        this.battleService = battleService;
        this.aiHintService = aiHintService;
    }

    /** 방 만들기. 201과 함께 방의 주소(Location)를 준다. */
    @PostMapping
    public ResponseEntity<BattleView> create(@AuthenticationPrincipal Jwt jwt, @RequestBody CreateBattleRequest request) {
        BattleView view = battleService.create(userIdOf(jwt), request.problemSlug());
        return ResponseEntity.created(URI.create("/api/battles/" + view.id())).body(view);
    }

    /** 초대 코드로 들어가기. 이미 그 방의 참가자면 다시 들어가도 같은 화면을 준다. */
    @PostMapping("/join")
    public BattleView join(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody JoinBattleRequest request) {
        return battleService.join(userIdOf(jwt), request.inviteCode());
    }

    @GetMapping("/{id}")
    public BattleView view(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return battleService.view(userIdOf(jwt), parseId(id));
    }

    @PostMapping("/{id}/ready")
    public BattleView ready(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return battleService.ready(userIdOf(jwt), parseId(id));
    }

    /**
     * 대결 제출. 연습 제출처럼 저장만 하고 202와 결과를 볼 주소(Location)를 바로 준다. 채점이 끝나면 낸 사람에게
     * SUBMISSION_RESULT가, 대결의 토픽에 OPPONENT_SUBMITTED(DONE)가 간다.
     */
    @PostMapping("/{id}/submissions")
    public ResponseEntity<SubmitResponse> submit(
            @AuthenticationPrincipal Jwt jwt, @PathVariable String id, @Valid @RequestBody BattleSubmitRequest request) {
        SubmitResponse response = battleService.submit(userIdOf(jwt), parseId(id), request.code());
        return ResponseEntity.accepted()
                .location(URI.create("/api/submissions/" + response.id()))
                .body(response);
    }

    /** 다음 단계의 힌트 열기. 본문은 응답으로 연 사람에게만 주고, 상대에게는 "몇 단계를 열었다"(HINT_USED)만 알린다. */
    @PostMapping("/{id}/hints")
    public BattleHint openHint(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return battleService.openHint(userIdOf(jwt), parseId(id));
    }

    /**
     * AI 힌트(3단계) 받기. 글 힌트를 모두 연 사람이 한 번 받는다. 본문에 편집기의 지금 코드를 보낸다. AI가 답할 때까지(몇 초,
     * 길면 app.ai-hint.timeout까지) 기다렸다가 받은 힌트를 준다. 본문은 연 사람에게만 가고, 상대에게는 HINT_USED(level 3)만
     * 간다. AI가 실패하면 503(AI_HINT_FAILED)이고 벌점은 없다. 이 요청의 처리는 트랜잭션 밖에서 한다(AiHintService).
     */
    @PostMapping("/{id}/ai-hint")
    public BattleHint requestAiHint(
            @AuthenticationPrincipal Jwt jwt, @PathVariable String id, @Valid @RequestBody AiHintRequest request) {
        return aiHintService.request(userIdOf(jwt), parseId(id), request.code());
    }

    /**
     * 나가기. 시작하기 전(WAITING)에만 받고 방을 닫는다(CANCELLED). 이미 닫힌 방이면 그대로 200이다. 이미 시작했으면
     * 409(BATTLE_ALREADY_STARTED), 끝났으면 409(BATTLE_OVER)다. 기권과 주소를 나눈 이유는 BattleService#leave에 적었다.
     */
    @PostMapping("/{id}/leave")
    public BattleView leave(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return battleService.leave(userIdOf(jwt), parseId(id));
    }

    /** 기권. 진행 중(카운트다운 포함)이고 종료 시각 전일 때만 받는다. 상대가 이긴다(FORFEIT). */
    @PostMapping("/{id}/forfeit")
    public BattleView forfeit(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return battleService.forfeit(userIdOf(jwt), parseId(id));
    }

    /** 토큰의 subject는 사용자 id다(JwtTokenService). */
    private static long userIdOf(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }

    /** 숫자가 아닌 id(예: /api/battles/abc)는 400이 아니라 "그런 대결은 없다"(404)로 답한다. */
    private static long parseId(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw new ApiException(ErrorCode.BATTLE_NOT_FOUND);
        }
    }
}
