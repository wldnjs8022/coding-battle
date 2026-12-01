package com.codingbattle.judge;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class JudgeMessagesTest {

    @Test
    void shortTextIsKeptAsItIs() {
        assertThat(JudgeMessages.truncate("Main.java:3: error", 2048)).isEqualTo("Main.java:3: error");
    }

    @Test
    void longTextIsCutWithoutBreakingAKoreanCharacter() {
        String text = "컴파일".repeat(1000); // 한 글자 3바이트, 모두 9000바이트

        String cut = JudgeMessages.truncate(text, 2048);

        byte[] bytes = cut.getBytes(StandardCharsets.UTF_8);
        assertThat(bytes).hasSizeLessThanOrEqualTo(2048);
        assertThat(cut).endsWith("…").doesNotContain("�");
        assertThat(text).startsWith(cut.substring(0, cut.length() - 1));
    }

    @Test
    void imageMissingMessageNamesTheImageAndTheGradleTask() {
        assertThat(JudgeMessages.imageMissing("coding-battle/judge-java:1"))
                .contains("coding-battle/judge-java:1")
                .contains("./gradlew :judge-core:buildJudgeImage");
    }
}
