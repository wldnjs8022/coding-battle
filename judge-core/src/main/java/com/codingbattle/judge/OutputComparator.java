package com.codingbattle.judge;

import java.util.Arrays;

/**
 * 제출 코드의 출력과 기대 출력을 줄 단위로 비교한다. 다음 차이는 봐준다.
 * <ul>
 *   <li>줄 끝의 공백, 탭, CR. 그래서 CRLF(윈도우 줄바꿈)와 LF가 같게 취급된다.</li>
 *   <li>맨 끝의 빈 줄. 마지막에 줄바꿈이 있든 없든, 여러 개든 같다.</li>
 * </ul>
 * 줄 앞의 공백과 중간의 빈 줄은 그대로 비교한다.
 *
 * <p>문자열로 바꾸지 않고 바이트 그대로 비교한다. 출력이 수 MB여도 줄마다 객체를 만들지 않는다.
 */
final class OutputComparator {

    private OutputComparator() {
    }

    static boolean matches(byte[] actual, byte[] expected) {
        LineCursor actualLines = new LineCursor(actual);
        LineCursor expectedLines = new LineCursor(expected);
        while (true) {
            boolean hasActual = actualLines.advance();
            boolean hasExpected = expectedLines.advance();
            if (!hasActual || !hasExpected) {
                // 한쪽이 끝났으면 다른 쪽에 남은 줄은 모두 빈 줄이어야 한다.
                return (!hasActual || actualLines.currentAndRestAreBlank())
                        && (!hasExpected || expectedLines.currentAndRestAreBlank());
            }
            if (!actualLines.currentLineEquals(expectedLines)) {
                return false;
            }
        }
    }

    /** 바이트 배열을 '\n' 기준으로 한 줄씩 훑는다. 현재 줄은 [start, end)이고 end는 줄 끝 공백을 뺀 위치다. */
    private static final class LineCursor {

        private final byte[] text;
        private int nextLineStart = 0;
        private int start;
        private int end;

        LineCursor(byte[] text) {
            this.text = text;
        }

        /** 다음 줄로 넘어간다. 더 읽을 줄이 없으면 false. "a\n"은 "a"와 빈 줄, 두 줄로 읽힌다. */
        boolean advance() {
            if (nextLineStart > text.length) {
                return false;
            }
            start = nextLineStart;
            int newline = start;
            while (newline < text.length && text[newline] != '\n') {
                newline++;
            }
            nextLineStart = newline + 1;
            end = newline;
            while (end > start && isTrailingSpace(text[end - 1])) {
                end--;
            }
            return true;
        }

        boolean currentLineEquals(LineCursor other) {
            return Arrays.equals(text, start, end, other.text, other.start, other.end);
        }

        boolean currentAndRestAreBlank() {
            do {
                if (end > start) {
                    return false;
                }
            } while (advance());
            return true;
        }

        private static boolean isTrailingSpace(byte b) {
            return b == ' ' || b == '\t' || b == '\r';
        }
    }
}
