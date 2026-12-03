package com.codingbattle.api.aihint;

import com.codingbattle.common.judge.Verdict;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * AI에게 힌트를 물을 때 넘기는 것. 참가자가 이미 볼 수 있는 것만 담는다. 문제의 정답 코드(problems/{slug}/solution/), 숨은
 * 테스트 데이터(tests/), 상대의 코드와 결과는 담지 않는다. 여기 없는 것은 프롬프트에 들어갈 수 없다({@link AiHintPrompt}).
 *
 * @param battleId     로그에 남길 대결
 * @param userId       로그에 남길 사람
 * @param statementMd  문제 본문(problems.statement_md). 본문에 적힌 예제는 참가자도 본다
 * @param timeLimitMs  테스트 하나의 시간 제한. 대결 화면에도 보인다. 시간 초과(TLE)를 설명할 때 쓴다
 * @param memoryMb     메모리 제한. 대결 화면에도 보인다
 * @param writtenHints 참가자가 이미 연 글 힌트(1단계부터)
 * @param code         참가자가 편집기에 지금 쓰고 있는 코드. 비어 있을 수 있다
 * @param lastResult   이 사람의 대결 제출 중 채점이 끝난 가장 최근 것의 결과. 아직 없으면 null
 */
public record AiHintQuestion(
        long battleId,
        long userId,
        String statementMd,
        int timeLimitMs,
        int memoryMb,
        List<String> writtenHints,
        String code,
        @Nullable LastResult lastResult) {

    public AiHintQuestion {
        Objects.requireNonNull(statementMd, "statementMd");
        writtenHints = List.copyOf(writtenHints);
        Objects.requireNonNull(code, "code");
    }

    /**
     * 채점이 끝난 제출 하나의 결과. 낸 사람이 대결 화면과 GET /api/submissions/{id}에서 이미 보는 값이다.
     *
     * @param failedCase 처음 틀린 테스트의 번호(예: "03"). 그 테스트의 입력과 출력은 담지 않는다
     * @param message    채점기의 설명(컴파일 에러, 예외 한 줄 등). 없으면 null
     */
    public record LastResult(Verdict verdict, @Nullable String failedCase, @Nullable String message) {

        public LastResult {
            Objects.requireNonNull(verdict, "verdict");
        }
    }
}
