package com.codingbattle.api.aihint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.codingbattle.common.judge.Verdict;
import com.codingbattle.common.problem.ProblemDefinition;
import com.codingbattle.common.problem.ProblemLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * 진짜 Claude를 한 번 불러 AI 힌트가 쓸 만한지 본다. 돈이 들고(한 번에 몇 센트) 키가 있어야 해서 ./gradlew build에는 들지 않고
 * 따로 돌린다(태그 {@value #TAG}, api/build.gradle의 aiHintLive).
 * <pre>
 *   ANTHROPIC_API_KEY=... ./gradlew :api:aiHintLive
 * </pre>
 *
 * <p>진짜 문제(problems/pair-sum)와 틀린 풀이를 보낸다. 풀이는 해시맵으로 O(N)에 세지만 답을 int에 담아, 답이 int를 넘는
 * 11번 테스트에서 틀린다(WA). 받은 답이 비어 있지 않은 한국어이고 코드 블록이 없는지 본다. 앱이 쓰는 그대로(Claude 클라이언트,
 * 프롬프트, 다듬기) 부르고, DB와 Spring은 띄우지 않는다.
 *
 * <p>걸린 시간, 토큰 수, 답한 모델, 받은 힌트를 build/reports/ai-hint-live/result.md에 남기고 화면에도 찍는다. 키는 어디에도
 * 남기지 않는다.
 */
@Tag(ClaudeAiHintLiveTest.TAG)
class ClaudeAiHintLiveTest {

    static final String TAG = "ai-hint-live";

    /** Gradle은 테스트를 api/ 폴더에서 돌린다. */
    private static final Path PAIR_SUM = Path.of("../problems/pair-sum");

    private static final String BUGGY_SOLUTION = """
            import java.io.*;
            import java.util.*;

            public class Main {
                public static void main(String[] args) throws IOException {
                    BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
                    StringTokenizer st = new StringTokenizer(br.readLine());
                    int n = Integer.parseInt(st.nextToken());
                    long k = Long.parseLong(st.nextToken());
                    Map<Long, Integer> seen = new HashMap<>();
                    int answer = 0;
                    st = new StringTokenizer(br.readLine());
                    for (int j = 0; j < n; j++) {
                        long a = Long.parseLong(st.nextToken());
                        answer += seen.getOrDefault(k - a, 0);
                        seen.merge(a, 1, Integer::sum);
                    }
                    System.out.println(answer);
                }
            }
            """;

    @Test
    void claudeGivesAShortKoreanHintWithoutCode() throws IOException {
        String apiKey = System.getenv("ANTHROPIC_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            fail("ANTHROPIC_API_KEY is not set, so Claude cannot be called. Run: ANTHROPIC_API_KEY=... ./gradlew :api:aiHintLive");
        }
        // application.yml의 기본값과 같은 설정이다.
        AiHintProperties properties = new AiHintProperties(true, apiKey, "claude-opus-5-5", "medium", Duration.ofSeconds(60));
        ProblemDefinition problem = new ProblemLoader().load(PAIR_SUM);
        AiHintQuestion question = new AiHintQuestion(0, 0, problem.statementMd(), problem.timeLimitMs(),
                problem.memoryMb(), problem.hints(), BUGGY_SOLUTION, new AiHintQuestion.LastResult(Verdict.WA, "11", null));

        AiHintAnswer answer;
        try (ClaudeAiHintClient client = ClaudeAiHintClient.connect(properties)) {
            answer = client.ask(question);
        }
        String hint = AiHintText.clean(answer.text());
        report(properties, answer, hint);

        assertThat(hint).as("the hint after cleaning").isNotBlank();
        assertThat(hint).as("the hint is Korean").containsPattern("[가-힣]");
        // 코드 블록을 여는 기호만 본다. 앱(AiHintText)과 같은 규칙이다. ```는 어디서든, ~~~는 줄 맨 앞에서만 코드 블록이다.
        // 문장 속의 "~~~"는 한국어에서 꾸밈으로 쓰고 앱도 그대로 보여 주므로 실패로 보지 않는다.
        assertThat(answer.text()).as("Claude's raw answer has no code block")
                .doesNotContain("```")
                .doesNotContainPattern("(?m)^[ \\t]{0,3}~{3,}");
        assertThat(hint.length()).isLessThanOrEqualTo(AiHintText.MAX_LENGTH);
    }

    private static void report(AiHintProperties properties, AiHintAnswer answer, String hint) throws IOException {
        String report = """
                # AI 힌트 실제 호출 (ClaudeAiHintLiveTest)

                - 때: %s
                - 문제: pair-sum, 틀린 풀이(답을 int에 담음), 마지막 판정 WA(11번)
                - 모델: %s%s, effort %s
                - 걸린 시간: %d ms
                - 토큰: 입력 %d, 출력 %d(생각 포함)
                - 다듬기 전 글 길이: %d자, 다듬은 뒤: %d자

                ## 받은 힌트

                %s
                """.formatted(Instant.now(), answer.model(), answer.fallback() ? " (다른 모델이 대신 답함)" : "",
                properties.effort(), answer.latency().toMillis(), answer.inputTokens(), answer.outputTokens(),
                answer.text().length(), hint.length(), hint);
        String dir = System.getProperty("aiHintLive.reportDir");
        if (dir != null) {
            Path file = Path.of(dir).resolve("result.md");
            Files.createDirectories(file.getParent());
            Files.writeString(file, report);
        }
        System.out.println(report);
    }
}
