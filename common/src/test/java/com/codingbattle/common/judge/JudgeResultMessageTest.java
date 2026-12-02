package com.codingbattle.common.judge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codingbattle.common.judge.JudgeResultMessage.Status;
import org.junit.jupiter.api.Test;

/** 판정(verdict)은 DONE일 때만, 그리고 DONE이면 반드시 있다. api는 이 약속을 믿고 DONE의 verdict를 그대로 저장한다. */
class JudgeResultMessageTest {

    @Test
    void judgingHasNoVerdict() {
        JudgeResultMessage judging = JudgeResultMessage.judging(7);

        assertThat(judging.status()).isEqualTo(Status.JUDGING);
        assertThat(judging.verdict()).isNull();
    }

    @Test
    void doneCarriesTheVerdictAndDetails() {
        JudgeResultMessage done = JudgeResultMessage.done(7, Verdict.WA, "03", 120, null);

        assertThat(done.status()).isEqualTo(Status.DONE);
        assertThat(done.verdict()).isEqualTo(Verdict.WA);
        assertThat(done.failedCase()).isEqualTo("03");
        assertThat(done.timeMs()).isEqualTo(120);
    }

    @Test
    void rejectsDoneWithoutAVerdictAndJudgingWithOne() {
        assertThatThrownBy(() -> new JudgeResultMessage(7, Status.DONE, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JudgeResultMessage(7, Status.JUDGING, Verdict.AC, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
