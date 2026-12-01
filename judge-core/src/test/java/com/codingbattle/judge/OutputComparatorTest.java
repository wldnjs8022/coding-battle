package com.codingbattle.judge;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OutputComparatorTest {

    // CSV 값 안의 \n, \r, \t는 아래 matches()에서 진짜 줄바꿈과 탭으로 바꾼다.
    @ParameterizedTest(name = "[{index}] \"{0}\" vs \"{1}\" -> {2}")
    @CsvSource(delimiter = '|', quoteCharacter = '"', textBlock = """
            "3\\n"            | "3\\n"          | true
            "3"               | "3\\n"          | true
            "3\\n\\n\\n"      | "3\\n"          | true
            "3\\r\\n4\\r\\n"  | "3\\n4\\n"      | true
            "3   \\n4\\t\\n"  | "3\\n4\\n"      | true
            "3\\n  \\n"       | "3"             | true
            ""                | ""              | true
            ""                | "\\n"           | true
            ""                | "3\\n"          | false
            "4\\n"            | "3\\n"          | false
            " 3\\n"           | "3\\n"          | false
            "3\\n\\n4\\n"     | "3\\n4\\n"      | false
            "3\\n4\\n"        | "3\\n"          | false
            "3\\n"            | "3\\n4\\n"      | false
            "YES\\nNO"        | "YES\\nNO\\n"   | true
            "YES\\nno"        | "YES\\nNO\\n"   | false
            """)
    void comparesLineByLineIgnoringTrailingWhitespaceAndTrailingBlankLines(String actual, String expected,
                                                                            boolean same) {
        assertThat(OutputComparator.matches(bytes(actual), bytes(expected))).isEqualTo(same);
    }

    private static byte[] bytes(String escaped) {
        String text = escaped.replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t");
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
