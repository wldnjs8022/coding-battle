package com.codingbattle.api.aihint;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI가 준 글을 힌트 상자에 넣기 전에 다듬는다. 프롬프트로 "코드를 쓰지 마라", "2~5문장"을 부탁해도 모델이 늘 지킨다는 보장은
 * 없어서, 화면에 나가기 전에 한 번 더 거른다. Spring도 네트워크도 쓰지 않는 글 처리라 단위 테스트로 본다(AiHintTextTest).
 *
 * <ol>
 *   <li>줄바꿈을 \n으로 맞춘다.</li>
 *   <li>코드 블록을 지운다. ``` 로 감싼 곳은 어디에 있든, ~~~ 로 감싼 곳은 줄 맨 앞에서 시작할 때만 지운다(한국어 글에서는
 *       "~~~"를 꾸밈으로도 쓰기 때문이다). 닫히지 않은 블록은 끝까지 지운다. 잘린 코드도 코드다.</li>
 *   <li>들여쓴 코드 블록도 지운다. 글의 처음이나 빈 줄 바로 뒤에서 4칸 이상(탭은 다음 4칸까지) 들여쓴 줄과, 그 블록에 이어지는
 *       들여쓴 줄이다. 힌트 상자는 마크다운으로 그리므로 이런 줄은 감싸는 기호가 없어도 코드로 보인다. 문단 바로 다음 줄을
 *       들여쓴 것은 마크다운에서도 그 문단에 이어지는 글이라 그대로 둔다. 목록 안의 들여쓰기는 따로 따지지 않는다. 프롬프트가
 *       목록을 쓰지 말라고 했다.</li>
 *   <li>빈 줄이 셋 이상 이어지면 둘로 줄이고 앞뒤 공백을 지운다.</li>
 *   <li>{@value #MAX_LENGTH}자를 넘으면 그 안의 마지막 문장 끝에서 자른다. 문장 끝이 없으면 {@value #MAX_LENGTH}자에서 자르고
 *       "…"을 붙인다.</li>
 * </ol>
 * 결과가 빈 글이면(코드 블록뿐이었던 답) 힌트로 쓰지 않는다. battle.AiHintService가 503(AI_HINT_FAILED)으로 답하고 아무것도
 * 적지 않는다. 그림(![](주소))은 여기서 지우지 않는다. 화면의 힌트 상자가 AI 힌트에서는 그림과 코드 블록을 그리지 않는다
 * (web/src/battle/BattlePanels.tsx의 HintBox).
 */
public final class AiHintText {

    /** 힌트의 최대 길이(글자 수). 2~5문장이면 넉넉히 들어간다. */
    static final int MAX_LENGTH = 800;

    /** 마크다운이 들여쓴 코드 블록으로 보는 들여쓰기(칸). */
    private static final int CODE_INDENT = 4;

    private static final Pattern BACKTICK_FENCE = Pattern.compile("(?s)(`{3,}).*?(?:\\1|\\z)");
    private static final Pattern TILDE_FENCE =
            Pattern.compile("(?ms)^[ \\t]{0,3}(~{3,}).*?(?:^[ \\t]{0,3}\\1~*[ \\t]*$|\\z)");
    private static final Pattern TRAILING_SPACES = Pattern.compile("(?m)[ \\t]+$");
    private static final Pattern MANY_BLANK_LINES = Pattern.compile("\\n{3,}");
    /** 문장이 끝나는 곳. 마침표, 물음표, 느낌표, 말줄임표 뒤에 공백이나 글의 끝이 오는 곳과 줄바꿈이다. 3.5의 점은 아니다. */
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?。…](?=\\s|$)|\\n");

    private AiHintText() {
    }

    /** 다듬은 힌트. 남는 것이 없으면 빈 문자열이다. */
    public static String clean(String raw) {
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');
        text = BACKTICK_FENCE.matcher(text).replaceAll("");
        text = TILDE_FENCE.matcher(text).replaceAll("");
        // 앞뒤 공백을 지우기 전에 한다. 지우고 나면 첫 줄의 들여쓰기가 사라져 코드가 글로 남는다.
        text = removeIndentedCode(text);
        text = TRAILING_SPACES.matcher(text).replaceAll("");
        text = MANY_BLANK_LINES.matcher(text).replaceAll("\n\n");
        return cap(text.strip());
    }

    /** 들여쓴 코드 블록의 줄을 뺀다(클래스 설명의 3). 빈 줄은 남겨 문단 사이로 둔다. */
    private static String removeIndentedCode(String text) {
        List<String> kept = new ArrayList<>();
        // 다음 줄이 들여쓴 코드 블록일 수 있는지. 글의 처음, 빈 줄 뒤, 이미 코드인 줄 뒤에서만 그렇다.
        boolean codeMayFollow = true;
        for (String line : text.split("\n", -1)) {
            boolean blank = line.isBlank();
            if (!blank && codeMayFollow && indentOf(line) >= CODE_INDENT) {
                continue;
            }
            kept.add(line);
            codeMayFollow = blank;
        }
        return String.join("\n", kept);
    }

    /** 줄 앞 들여쓰기의 칸 수. 탭은 마크다운처럼 다음 4의 배수 칸까지 간다. */
    private static int indentOf(String line) {
        int columns = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') {
                columns++;
            } else if (c == '\t') {
                columns += CODE_INDENT - columns % CODE_INDENT;
            } else {
                break;
            }
        }
        return columns;
    }

    private static String cap(String text) {
        if (text.length() <= MAX_LENGTH) {
            return text;
        }
        int cut = -1;
        Matcher sentenceEnd = SENTENCE_END.matcher(text);
        while (sentenceEnd.find() && sentenceEnd.end() <= MAX_LENGTH) {
            cut = sentenceEnd.end();
        }
        if (cut <= 0) {
            // 한 문장이 너무 길다. 글자가 깨지지 않게(서로게이트 쌍 가운데에서 자르지 않게) 자르고 잘렸다고 알린다.
            int end = Character.isHighSurrogate(text.charAt(MAX_LENGTH - 1)) ? MAX_LENGTH - 1 : MAX_LENGTH;
            return text.substring(0, end).strip() + "…";
        }
        return text.substring(0, cut).strip();
    }
}
