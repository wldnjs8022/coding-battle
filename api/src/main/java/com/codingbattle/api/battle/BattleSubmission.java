package com.codingbattle.api.battle;

import com.codingbattle.api.submission.SubmissionStatus;
import com.codingbattle.common.judge.Verdict;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 대결에서 낸 제출 하나. submissions 행에서 대결에 필요한 열만 읽은 것이다. 코드와 message는 읽지 않는다.
 *
 * @param verdict    판정. 채점이 끝나기(DONE) 전에는 null
 * @param failedCase 처음 틀린 테스트 이름. 낸 사람에게만 보여 준다
 * @param timeMs     가장 오래 걸린 테스트의 실행 시간(ms). 낸 사람에게만 보여 준다
 */
public record BattleSubmission(
        long id,
        long userId,
        Instant submittedAt,
        SubmissionStatus status,
        @Nullable Verdict verdict,
        @Nullable String failedCase,
        @Nullable Integer timeMs) {
}
