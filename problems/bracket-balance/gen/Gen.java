import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

// bracket-balance(괄호 짝 맞추기) 테스트 입력 생성기. tests/의 .in 파일을 모두 다시 쓴다.
// 테스트마다 시드를 고정해 두어서 몇 번을 돌려도 같은 파일이 나온다.
//
// problems/bracket-balance 폴더에서 아래 두 명령을 차례로 실행한다.
//   1) 입력 다시 만들기 (tests/01.in ~ tests/16.in을 덮어쓴다)
//      java gen/Gen.java tests
//   2) 정답 풀이로 출력 다시 만들기
//      for f in tests/*.in; do java -Xmx192m solution/Main.java < "$f" > "${f%.in}.out"; done
//
// java에 .java 파일을 바로 넘기면 메모리 안에서 컴파일해 실행하므로 .class 파일이 남지 않는다.
//
// 번호  T     길이            YES/NO   내용
// 01    5     2~8             2/3      예제 1
// 02    4     4~8             2/2      예제 2
// 03    1     1               0/1      최소 크기. 여는 괄호 하나
// 04    1     2               1/0      최소 크기의 올바른 문자열
// 05    744   1~4             21/723   길이 1~3인 문자열 전부, 길이 4 중 여는 괄호가 두 개인 문자열 전부
// 06    52    1~12            18/34    손으로 고른 함정 (스택 비우기, 교차, 짝 없는 닫는 괄호, 홀수 길이)
// 07    1000  1~20            534/466  짧은 무작위 문자열
// 08    200   127~4,928       98/102   중간 길이 무작위 문자열
// 09    1000  1,000           533/467  길이의 합이 최대(1,000,000). 모두 짝수 길이라 홀짝만 봐서는 못 거른다
// 10    10    100,000         10/0     긴 올바른 문자열. 깊이 1부터 9,109까지 여러 모양
// 11    10    99,999~100,000  0/10     긴 틀린 문자열. 틀린 곳이 맨 앞, 가운데, 맨 끝에 있다
// 12    1     100,000         1/0      깊이 50,000의 중첩. 재귀로 풀면 스택이 넘친다
// 13    1     100,000         0/1      여는 괄호만 100,000개 (깊이 100,000)
// 14    10    100,000         5/5      깊은 중첩 10개. Brute 같은 O(N^2) 풀이는 시간 초과
// 15    20    50,000          10/10    종류별 개수는 맞지만 짝이 교차하는 함정
// 16    1000  1~100,000       527/473  긴 문자열 5개와 짧은 문자열 995개를 섞었다
public class Gen {

    private static final String BRACKETS = "()[]{}";
    private static final String OPENERS = "([{";
    private static final String CLOSERS = ")]}";

    private static final int MAX_T = 1_000;
    private static final int MAX_LENGTH = 100_000;
    private static final int MAX_TOTAL_LENGTH = 1_000_000;

    public static void main(String[] args) throws IOException {
        Path testsDir = Path.of(args.length > 0 ? args[0] : "tests");
        Files.createDirectories(testsDir);

        // 01, 02는 problem.md의 예제 1, 2와 한 글자도 다르지 않아야 한다.
        write(testsDir, "01", List.of("{}()[]", "{[()()]}", "[{]}", "(()", "}{"));
        write(testsDir, "02", List.of("[{}](())", "((]]", "{()}[[]]", "())("));
        write(testsDir, "03", List.of("("));
        write(testsDir, "04", List.of("{}"));
        write(testsDir, "05", allTinyStrings());
        write(testsDir, "06", traps());
        write(testsDir, "07", randomStrings(new Random(7), 1_000, 2, 20, true));
        write(testsDir, "08", randomStrings(new Random(8), 200, 100, 5_000, true));
        write(testsDir, "09", randomStrings(new Random(9), 1_000, 1_000, 1_000, false));
        write(testsDir, "10", longValid(new Random(10)));
        write(testsDir, "11", longInvalid(new Random(11)));
        write(testsDir, "12", List.of(layeredNesting()));
        write(testsDir, "13", List.of(randomChars(new Random(13), MAX_LENGTH, OPENERS)));
        write(testsDir, "14", deepNesting(new Random(14)));
        write(testsDir, "15", crossingTraps(new Random(15)));
        write(testsDir, "16", mixedSizes(new Random(16)));
    }

    // ---------------------------------------------------------------- 테스트별 내용

    /** 길이 1~3인 문자열 전부와, 길이 4 중 여는 괄호와 닫는 괄호가 두 개씩인 문자열 전부 (6 + 36 + 216 + 486개). */
    static List<String> allTinyStrings() {
        List<String> result = new ArrayList<>();
        int count = 1;
        for (int length = 1; length <= 4; length++) {
            count *= BRACKETS.length();
            for (int code = 0; code < count; code++) {
                String s = fromCode(code, length);
                if (length < 4 || countOpeners(s) == 2) {
                    result.add(s);
                }
            }
        }
        return result;
    }

    /** 잘못 짠 풀이가 걸리기 쉬운 짧은 경우를 손으로 모았다. */
    static List<String> traps() {
        return List.of(
                // 문자열마다 스택을 새로 비우지 않으면 둘째 줄이 YES로 나온다.
                "((", "))",
                "([", "])",
                // 틀린 곳에서 바로 멈추면 스택에 "(("가 남는다. 다음 줄로 넘어갈 때 비우지 않으면 둘째 줄이 YES가 된다.
                "(((]", "))",
                // 종류가 다르거나 짝이 교차한다.
                "(]", "[)", "{)", "(}", "([)]", "{[}]", "[(])", "({)}", "{(})",
                // 짝이 없는 닫는 괄호가 나온다. 빈 스택에서 꺼내려다 예외가 나기 쉽다.
                ")", "]", "}", ")(", "][", "}{", "())(", "[]][", "()))((",
                // 끝에 닫히지 않은 괄호가 남거나 닫는 괄호가 하나 더 있다. 마지막 글자를 빠뜨리면 틀린다.
                "(", "{", "(()", "())", "()(", "()]", "[[]", "{}{}{",
                // 여는 괄호만, 닫는 괄호만
                "((((((((((", "]]]]]]]]]]",
                // 올바른 문자열
                "()", "[]", "{}", "()[]{}", "{}[]()", "([]{})", "{[()]}", "[()]{}", "(){[]}",
                "(([]){})", "[[[]]]", "([{}])", "{{[[(())]]}}", "()()()()()", "[{()}](){}[]",
                "(()(()))", "(())(())", "{()[]}");
    }

    /** 길이 100,000인 올바른 문자열 10개. 모양이 저마다 다르다. */
    static List<String> longValid(Random rnd) {
        int n = MAX_LENGTH;
        List<String> result = new ArrayList<>();
        result.add(randomValid(rnd, n, 0.5, OPENERS));                    // 무작위 모양
        result.add(randomValid(rnd, n, 0.5, "("));                        // 소괄호만
        result.add(randomValid(rnd, n, 0.0, OPENERS));                    // 깊이 1: 짝 5만 개가 나란히
        result.add("(" + randomValid(rnd, n - 2, 0.0, OPENERS) + ")");    // 바깥 짝 하나 안에 짝이 나란히
        result.add(randomValid(rnd, n, 0.3, OPENERS));                    // 얕게
        result.add(randomValid(rnd, n, 0.55, "[{"));                      // 조금 깊게
        StringBuilder mountains = new StringBuilder();
        for (int i = 0; i < 50; i++) {
            mountains.append(nested(rnd, 1_000, OPENERS));                // 깊이 1,000짜리 산 50개
        }
        result.add(mountains.toString());
        result.add(wrap(rnd, 5_000, OPENERS, randomValid(rnd, n - 10_000, 0.5, OPENERS)));  // 5,000겹 안에 무작위 모양
        result.add(randomValid(rnd, n, 0.5, "{"));                        // 중괄호만
        result.add(randomValid(rnd, n, 0.45, OPENERS));
        return result;
    }

    /** 길이 99,999~100,000인 틀린 문자열 10개. 틀린 곳이 맨 앞, 가운데, 맨 끝에 고루 있다. */
    static List<String> longInvalid(Random rnd) {
        int n = MAX_LENGTH;
        List<String> result = new ArrayList<>();
        result.add(randomValid(rnd, n - 2, 0.5, OPENERS) + ")(");                // 다 닫은 뒤 짝 없는 닫는 괄호. 개수는 맞다
        result.add(")" + randomValid(rnd, n - 2, 0.5, OPENERS) + "(");           // 닫는 괄호로 시작한다
        result.add(changeTypeAt(rnd, randomValid(rnd, n, 0.5, OPENERS), n - 1)); // 맨 끝 글자의 종류를 바꿨다
        result.add(randomValid(rnd, n - 2, 0.5, OPENERS) + "(");                 // 홀수 길이. 여는 괄호가 남는다
        result.add(randomValid(rnd, n - 2, 0.45, OPENERS) + "]");                // 홀수 길이. 닫는 괄호가 하나 더 있다
        result.add(crossNear(randomValid(rnd, n, 0.5, OPENERS), n / 2));         // 가운데쯤에서 짝이 교차한다
        result.add(changeTypeAt(rnd, randomValid(rnd, n, 0.5, OPENERS), n / 2)); // 가운데 글자 하나의 종류를 바꿨다
        result.add(randomChars(rnd, n, CLOSERS));                                // 닫는 괄호만
        result.add(flipDirectionAt(randomValid(rnd, n, 0.5, OPENERS), n - 1));   // 마지막 닫는 괄호가 여는 괄호로 바뀌었다
        result.add(randomValid(rnd, 60_000, 0.5, OPENERS) + ")"
                + randomValid(rnd, n - 60_002, 0.5, OPENERS) + "(");            // 가운데에 짝 없는 닫는 괄호. 개수는 맞다
        return result;
    }

    /**
     * 깊이 50,000의 올바른 중첩 하나. 안쪽부터 {}, [], () 순서로 층을 쌓으면
     * Brute처럼 짝을 지우는 풀이는 한 바퀴에 한 겹씩밖에 지우지 못한다.
     */
    static String layeredNesting() {
        String open = "(".repeat(20_000) + "[".repeat(15_000) + "{".repeat(15_000);
        return open + closingOf(open);
    }

    /**
     * 길이 100,000인 깊은 중첩 10개 (YES 5개, NO 5개). 재귀로 짜면 스택이 넘치고,
     * Brute처럼 짝을 지우고 처음부터 다시 훑는 O(N^2) 풀이는 시간 안에 끝나지 않는다.
     */
    static List<String> deepNesting(Random rnd) {
        int half = MAX_LENGTH / 2;
        List<String> result = new ArrayList<>();
        result.add("(".repeat(half) + ")".repeat(half));                                 // YES
        result.add(changeTypeAt(rnd, nested(rnd, half, OPENERS), half));                 // NO: 가장 안쪽 짝의 종류가 다르다
        result.add(nested(rnd, half, OPENERS));                                          // YES
        result.add("(".repeat(half + 1) + ")".repeat(half - 1));                         // NO: 여는 괄호 두 개가 남는다
        result.add(randomValid(rnd, MAX_LENGTH, 0.9, OPENERS));                          // YES: 깊게 올라갔다 내려오는 산
        result.add(changeTypeAt(rnd, nested(rnd, half, OPENERS), MAX_LENGTH - 1));       // NO: 가장 바깥 짝의 종류가 다르다
        result.add("(".repeat(half - 1) + ")(" + ")".repeat(half - 1));                  // YES: 가장 안쪽에 짝이 둘
        result.add("(".repeat(half - 1) + ")".repeat(half) + "(");                       // NO: 끝에서 두 번째 글자가 짝이 없다
        result.add(wrap(rnd, half / 2, OPENERS, randomValid(rnd, half, 0.0, OPENERS)));  // YES: 25,000겹 안에 짝이 나란히
        result.add(crossNear(nested(rnd, half, "[{"), half + half / 2));                 // NO: 닫는 쪽 가운데에서 교차한다
        return result;
    }

    /**
     * 길이 50,000인 문자열 20개 (YES 10개, NO 10개). 틀린 것은 종류별 개수가 맞고, 왼쪽부터 종류별로
     * 세어 나가도 음수가 되지 않는다. 순서는 보지 않고 종류별 개수만 세는 풀이를 걸러 낸다.
     */
    static List<String> crossingTraps(Random rnd) {
        int n = 50_000;
        List<String> result = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            result.add(randomValid(rnd, n, 0.5, OPENERS));
        }
        for (int i = 0; i < 5; i++) {
            result.add(crossNear(randomValid(rnd, n, 0.5, OPENERS), rnd.nextInt(n - 1)));
        }
        for (int i = 0; i < 5; i++) {
            String valid = randomValid(rnd, n - 4, 0.5, OPENERS);
            int at = rnd.nextInt(valid.length() + 1);
            result.add(valid.substring(0, at) + "([)]" + valid.substring(at));
        }
        Collections.shuffle(result, rnd);
        return result;
    }

    /** 길이 100,000 안팎인 문자열 5개와 길이 100 이하인 문자열 995개를 섞는다. */
    static List<String> mixedSizes(Random rnd) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            result.add(randomString(rnd, MAX_LENGTH, true));
        }
        result.addAll(randomStrings(rnd, 995, 2, 100, true));
        Collections.shuffle(result, rnd);
        return result;
    }

    // ---------------------------------------------------------------- 문자열 만들기

    /** count개의 문자열. 길이는 minLength~maxLength 사이의 짝수이고, allowOdd면 그보다 1 짧을 수도 있다. */
    static List<String> randomStrings(Random rnd, int count, int minLength, int maxLength, boolean allowOdd) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int evenLength = minLength + 2 * rnd.nextInt((maxLength - minLength) / 2 + 1);
            result.add(randomString(rnd, evenLength, allowOdd));
        }
        return result;
    }

    /**
     * 길이 evenLength인 문자열 하나. 절반은 올바른 문자열이고, 나머지는 올바른 문자열을 한 군데
     * 고치거나 아무렇게나 만든 것이다. allowOdd면 한 글자를 지워 홀수 길이로 만들기도 한다.
     */
    static String randomString(Random rnd, int evenLength, boolean allowOdd) {
        String valid = randomValid(rnd, evenLength, 0.35 + 0.2 * rnd.nextDouble(), OPENERS);
        return switch (rnd.nextInt(10)) {
            case 0, 1, 2, 3, 4 -> valid;
            case 5 -> changeTypeAt(rnd, valid, rnd.nextInt(evenLength));   // 항상 NO
            case 6 -> swapAt(valid, rnd.nextInt(evenLength - 1));          // 대개 NO지만 "(())" -> "()()"처럼 YES일 때도 있다
            case 7 -> moveOne(rnd, valid);                                 // YES일 수도, NO일 수도 있다
            case 8 -> allowOdd
                    ? deleteAt(valid, rnd.nextInt(evenLength))             // 홀수 길이라 항상 NO
                    : flipDirectionAt(valid, rnd.nextInt(evenLength));     // 여는 괄호와 닫는 괄호의 수가 달라 항상 NO
            default -> randomChars(rnd, evenLength, BRACKETS);
        };
    }

    /**
     * 길이 length(짝수)인 올바른 문자열을 무작위로 만든다. 남은 칸으로 모두 닫을 수 있을 때만 새로 연다.
     * openChance가 0.5보다 크면 깊게, 작으면 얕게 중첩되고, 0이면 짝이 나란히 늘어선다.
     */
    static String randomValid(Random rnd, int length, double openChance, String openers) {
        if (length % 2 != 0) {
            throw new IllegalArgumentException("올바른 문자열의 길이는 짝수여야 한다: " + length);
        }
        StringBuilder sb = new StringBuilder(length);
        char[] stack = new char[length / 2];
        int depth = 0;
        for (int i = 0; i < length; i++) {
            int remaining = length - i;
            boolean open;
            if (depth == 0) {
                open = true;
            } else if (depth == remaining) {
                open = false;
            } else {
                open = rnd.nextDouble() < openChance;
            }
            if (open) {
                char c = openers.charAt(rnd.nextInt(openers.length()));
                stack[depth++] = c;
                sb.append(c);
            } else {
                sb.append(closerOf(stack[--depth]));
            }
        }
        return sb.toString();
    }

    /** 무작위 종류의 여는 괄호 depth개를 연달아 열고 거꾸로 모두 닫는다. 예: "([{" + "}])" */
    static String nested(Random rnd, int depth, String openers) {
        return wrap(rnd, depth, openers, "");
    }

    /** inner를 무작위 종류의 괄호 depth겹으로 감싼다. */
    static String wrap(Random rnd, int depth, String openers, String inner) {
        String open = randomChars(rnd, depth, openers);
        return open + inner + closingOf(open);
    }

    /** 여는 괄호들을 안쪽부터 모두 닫는 문자열. 예: "([{" -> "}])" */
    static String closingOf(String open) {
        StringBuilder sb = new StringBuilder(open.length());
        for (int i = open.length() - 1; i >= 0; i--) {
            sb.append(closerOf(open.charAt(i)));
        }
        return sb.toString();
    }

    /** alphabet의 글자를 무작위로 length개 늘어놓는다. */
    static String randomChars(Random rnd, int length, String alphabet) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(alphabet.charAt(rnd.nextInt(alphabet.length())));
        }
        return sb.toString();
    }

    /** code를 6진법 length자리 수로 보고 자리마다 괄호 문자 하나로 바꾼다. */
    static String fromCode(int code, int length) {
        char[] chars = new char[length];
        int rest = code;
        for (int i = length - 1; i >= 0; i--) {
            chars[i] = BRACKETS.charAt(rest % BRACKETS.length());
            rest /= BRACKETS.length();
        }
        return new String(chars);
    }

    // ---------------------------------------------------------------- 문자열 고치기

    /**
     * i번째 글자를 방향은 그대로 두고 다른 종류로 바꾼다. 예: ')' -> ']' 또는 '}'
     * 여는 괄호와 닫는 괄호의 자리가 그대로라 짝을 짓는 방식도 그대로이므로, 올바른 문자열에 쓰면
     * 바꾼 글자가 든 짝의 종류가 어긋나서 항상 틀린 문자열이 된다.
     */
    static String changeTypeAt(Random rnd, String s, int i) {
        char c = s.charAt(i);
        String group = OPENERS.indexOf(c) >= 0 ? OPENERS : CLOSERS;
        int type = group.indexOf(c);
        return replaceAt(s, i, group.charAt((type + 1 + rnd.nextInt(2)) % 3));
    }

    /** i번째 글자를 같은 종류의 반대 방향 괄호로 바꾼다. 예: '(' -> ')' */
    static String flipDirectionAt(String s, int i) {
        char c = s.charAt(i);
        int type = OPENERS.indexOf(c);
        char flipped = type >= 0 ? CLOSERS.charAt(type) : OPENERS.charAt(CLOSERS.indexOf(c));
        return replaceAt(s, i, flipped);
    }

    /**
     * from 자리부터 찾아서 처음 나오는, 종류가 다른 닫는 괄호 두 개가 붙은 곳을 맞바꾼다. 예: "([])" -> "([)]"
     * 올바른 문자열에 쓰면 종류별 개수는 그대로인 채 두 짝이 교차해서 항상 틀린 문자열이 된다.
     */
    static String crossNear(String s, int from) {
        for (int k = 0; k < s.length() - 1; k++) {
            int i = (from + k) % (s.length() - 1);
            char a = s.charAt(i);
            char b = s.charAt(i + 1);
            if (CLOSERS.indexOf(a) >= 0 && CLOSERS.indexOf(b) >= 0 && a != b) {
                return swapAt(s, i);
            }
        }
        throw new IllegalStateException("교차시킬 자리가 없다");
    }

    /** 한 글자를 빼서 다른 자리에 넣는다. 길이와 종류별 개수는 그대로다. */
    static String moveOne(Random rnd, String s) {
        int from = rnd.nextInt(s.length());
        String rest = deleteAt(s, from);
        int to = rnd.nextInt(rest.length() + 1);
        return rest.substring(0, to) + s.charAt(from) + rest.substring(to);
    }

    static String swapAt(String s, int i) {
        char[] chars = s.toCharArray();
        char tmp = chars[i];
        chars[i] = chars[i + 1];
        chars[i + 1] = tmp;
        return new String(chars);
    }

    static String replaceAt(String s, int i, char c) {
        return s.substring(0, i) + c + s.substring(i + 1);
    }

    static String deleteAt(String s, int i) {
        return s.substring(0, i) + s.substring(i + 1);
    }

    static char closerOf(char opener) {
        return CLOSERS.charAt(OPENERS.indexOf(opener));
    }

    static int countOpeners(String s) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            if (OPENERS.indexOf(s.charAt(i)) >= 0) {
                count++;
            }
        }
        return count;
    }

    // ---------------------------------------------------------------- 파일 쓰기

    static void write(Path testsDir, String name, List<String> strings) throws IOException {
        check(name, strings);
        StringBuilder sb = new StringBuilder();
        sb.append(strings.size()).append('\n');
        for (String s : strings) {
            sb.append(s).append('\n');
        }
        Files.writeString(testsDir.resolve(name + ".in"), sb);
    }

    /** 제한을 벗어난 입력을 실수로 만들지 않도록 파일을 쓰기 전에 확인한다. */
    static void check(String name, List<String> strings) {
        if (strings.isEmpty() || strings.size() > MAX_T) {
            throw new IllegalStateException(name + ": T가 범위를 벗어났다: " + strings.size());
        }
        long total = 0;
        for (String s : strings) {
            if (s.isEmpty() || s.length() > MAX_LENGTH) {
                throw new IllegalStateException(name + ": 문자열 길이가 범위를 벗어났다: " + s.length());
            }
            for (int i = 0; i < s.length(); i++) {
                if (BRACKETS.indexOf(s.charAt(i)) < 0) {
                    throw new IllegalStateException(name + ": 괄호가 아닌 문자가 있다: " + s.charAt(i));
                }
            }
            total += s.length();
        }
        if (total > MAX_TOTAL_LENGTH) {
            throw new IllegalStateException(name + ": 길이의 합이 제한보다 크다: " + total);
        }
    }
}
