package com.codingbattle.api.practice;

import com.codingbattle.api.battle.BattleRepository;
import com.codingbattle.api.problem.Problem;
import com.codingbattle.api.problem.ProblemRepository;
import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * 연습 화면의 글 힌트. 대결의 글 힌트와 같은 글(문제 폴더 hints.md의 앞의 두 개)을 벌점 없이 한 단계씩 준다. AI 힌트는
 * 돈이 들고 코드를 밖으로 보내므로 대결에서만 받는다.
 *
 * <p>연습 문제는 대결과 같은 문제다. 그래서 끝나지 않은 대결(WAITING, IN_PROGRESS, FINISHING)의 참가자에게는 어느 문제의
 * 힌트도 주지 않는다({@link ErrorCode#PRACTICE_HINTS_LOCKED}). 한 번에 한 단계만 주는 것도 그래서다. 두 단계를 한꺼번에
 * 주면 대결 전에 2단계까지 받아 두었다가 대결 중에 읽을 수 있다. 단계마다 따로 받으면 여는 그때마다 참여 중인지 본다.
 *
 * <p>problem 패키지에 두지 않은 것은 참여 중인지 보려면 battle 패키지가 필요한데, battle이 이미 problem을 쓰기 때문이다.
 * 두 패키지가 서로 기대지 않게 따로 둔다.
 */
@RestController
public class PracticeHintController {

    private final ProblemRepository problemRepository;
    private final BattleRepository battleRepository;

    public PracticeHintController(ProblemRepository problemRepository, BattleRepository battleRepository) {
        this.problemRepository = problemRepository;
        this.battleRepository = battleRepository;
    }

    /**
     * level단계 힌트. 이 순서로 본다. 문제가 없으면 404(PROBLEM_NOT_FOUND), 끝나지 않은 대결에 참여 중이면
     * 409(PRACTICE_HINTS_LOCKED, 그 대결의 battleId를 싣는다), 그 단계의 힌트가 없으면 404(HINT_NOT_FOUND)다. 단계는 int로
     * 받으므로 정수가 아니거나 int를 넘으면(abc, 1.5, 2147483648) 이 메서드에 오기 전에 400(INVALID_REQUEST)이다.
     *
     * <p>아무것도 적지 않는다. 1단계를 먼저 열었는지도 보지 않는다. 벌점이 없으니 순서를 지킬 까닭이 없고, 차례대로 여는 것은
     * 화면이 한다. 읽기만 하므로 트랜잭션도 따로 열지 않는다.
     */
    @GetMapping("/api/problems/{slug}/hints/{level}")
    public PracticeHintResponse hint(
            @AuthenticationPrincipal Jwt jwt, @PathVariable String slug, @PathVariable int level) {
        Problem problem = problemRepository.findBySlug(slug)
                .orElseThrow(() -> new ApiException(ErrorCode.PROBLEM_NOT_FOUND));
        battleRepository.findActiveBattleIdOf(userIdOf(jwt)).ifPresent(battleId -> {
            throw new ApiException(ErrorCode.PRACTICE_HINTS_LOCKED, Map.of("battleId", battleId));
        });
        List<String> hints = problem.getHints();
        if (level < 1 || level > hints.size()) {
            throw new ApiException(ErrorCode.HINT_NOT_FOUND);
        }
        return new PracticeHintResponse(level, hints.get(level - 1));
    }

    /** 토큰의 subject는 사용자 id다(JwtTokenService). */
    private static long userIdOf(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }
}
