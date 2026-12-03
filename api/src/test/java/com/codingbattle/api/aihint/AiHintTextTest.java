package com.codingbattle.api.aihint;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** AI가 준 글을 힌트 상자에 넣기 전에 다듬는 규칙. */
class AiHintTextTest {

    @Test
    void aPlainHintOnlyLosesItsSurroundingSpace() {
        assertThat(AiHintText.clean("  \n합을 int에 담고 있어요. long을 써 보세요.\r\n\n"))
                .isEqualTo("합을 int에 담고 있어요. long을 써 보세요.");
    }

    @Test
    void fencedCodeBlocksAreRemovedWherever() {
        String answer = """
                정렬한 뒤 두 포인터를 쓰면 돼요.

                ```java
                Arrays.sort(a);
                ```

                포인터가 엇갈리면 멈추세요.
                ~~~
                int i = 0;
                ~~~
                마지막 문장이에요. 인라인 ```int x = 1;``` 도 지워요.""";

        // 코드 블록이 있던 자리는 빈 줄(문단 사이)로 남는다.
        assertThat(AiHintText.clean(answer)).isEqualTo("""
                정렬한 뒤 두 포인터를 쓰면 돼요.

                포인터가 엇갈리면 멈추세요.

                마지막 문장이에요. 인라인  도 지워요.""");
    }

    /** 닫히지 않은 코드 블록(답이 잘렸다)은 끝까지 지운다. 잘린 코드도 코드다. */
    @Test
    void anUnclosedFenceRemovesTheRest() {
        assertThat(AiHintText.clean("반복문의 끝 조건을 보세요.\n```java\nfor (int i = 0; i <= n; i++) {"))
                .isEqualTo("반복문의 끝 조건을 보세요.");
    }

    /**
     * 글의 처음이나 빈 줄 뒤에서 4칸 이상(탭은 4칸) 들여쓴 줄은 마크다운에서 코드 블록이다. 감싸는 기호가 없어도 힌트 상자가 코드로
     * 그리므로 지운다. 블록 안의 빈 줄을 건너 이어지는 들여쓴 줄도 같은 블록이다. 문단 바로 다음 줄을 들여쓴 것은 그 문단에
     * 이어지는 글이라 남긴다.
     */
    @Test
    void indentedCodeBlocksAreRemovedToo() {
        String answer = "    int count = 0;\n"
                + "앞 문장이에요.\n"
                + "\n"
                + "    long answer = 0;\n"
                + "    answer += seen.get(k - a);\n"
                + "\n"
                + "\tfor (int i = 0; i < n; i++) { }\n"
                + "  \t  return answer;\n"
                + "뒤 문장이에요.\n"
                + "    문단에 이어지는 줄이에요.";

        assertThat(AiHintText.clean(answer)).isEqualTo("앞 문장이에요.\n\n뒤 문장이에요.\n    문단에 이어지는 줄이에요.");
        // 코드 블록뿐인 답은 남는 것이 없다(503).
        assertThat(AiHintText.clean("\n    public class Main { }\n\n    // 끝\n")).isEmpty();
    }

    /** 한국어 글에서 "~~~"는 꾸밈으로도 쓴다. 줄 맨 앞이 아니면 코드 블록으로 보지 않는다. */
    @Test
    void tildesInsideASentenceAreNotAFence() {
        assertThat(AiHintText.clean("거의 다 왔어요~~~ 마지막 줄의 출력 형식만 보세요."))
                .isEqualTo("거의 다 왔어요~~~ 마지막 줄의 출력 형식만 보세요.");
    }

    @Test
    void anAnswerThatIsOnlyCodeLeavesNothing() {
        assertThat(AiHintText.clean("```java\npublic class Main { }\n```")).isEmpty();
        assertThat(AiHintText.clean("   \n ")).isEmpty();
    }

    @Test
    void manyBlankLinesBecomeOne() {
        assertThat(AiHintText.clean("첫 문장이에요.\n\n\n\n둘째 문장이에요.")).isEqualTo("첫 문장이에요.\n\n둘째 문장이에요.");
    }

    /** 800자를 넘으면 그 안의 마지막 문장 끝에서 자른다. 3.5 같은 수의 점은 문장 끝이 아니다. */
    @Test
    void aLongAnswerIsCutAtTheLastSentenceThatFits() {
        String sentence = "값이 3.5배로 커지면 시간 안에 끝나지 않아요. ";   // 28자
        String answer = sentence.repeat(40);                           // 1120자

        String cleaned = AiHintText.clean(answer);

        assertThat(cleaned.length()).isLessThanOrEqualTo(AiHintText.MAX_LENGTH);
        assertThat(cleaned).endsWith("끝나지 않아요.").startsWith(sentence.strip());
        assertThat(cleaned.length()).isGreaterThan(AiHintText.MAX_LENGTH - sentence.length());
    }

    /** 문장 끝이 하나도 없는 긴 글은 800자에서 자르고 잘렸다고 알린다. */
    @Test
    void aLongAnswerWithoutSentenceEndsIsCutHard() {
        String cleaned = AiHintText.clean("가".repeat(1000));

        assertThat(cleaned).isEqualTo("가".repeat(AiHintText.MAX_LENGTH) + "…");
    }
}
