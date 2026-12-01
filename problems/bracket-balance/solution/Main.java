import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayDeque;
import java.util.Deque;

public class Main {

    public static void main(String[] args) throws IOException {
        BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
        int t = Integer.parseInt(br.readLine().trim());

        StringBuilder out = new StringBuilder();
        for (int i = 0; i < t; i++) {
            String s = br.readLine().trim();
            out.append(isBalanced(s) ? "YES" : "NO").append('\n');
        }
        System.out.print(out);
    }

    // 여는 괄호가 10만 개까지 쌓일 수 있어서(올바른 문자열도 5만 겹까지 중첩된다) 재귀 대신 스택과 반복문을 쓴다.
    // 글자마다 한 번씩만 보므로 O(길이)다.
    static boolean isBalanced(String s) {
        Deque<Character> stack = new ArrayDeque<>();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(' || c == '[' || c == '{') {
                stack.push(c);
                continue;
            }
            // 닫는 괄호는 아직 닫히지 않은 괄호 중 가장 최근에 연 것과 짝이 맞아야 한다.
            if (stack.isEmpty()) {
                return false;
            }
            char open = stack.pop();
            if (open != openerOf(c)) {
                return false;
            }
        }
        return stack.isEmpty();
    }

    private static char openerOf(char closer) {
        return switch (closer) {
            case ')' -> '(';
            case ']' -> '[';
            case '}' -> '{';
            default -> throw new IllegalArgumentException("괄호가 아닌 문자: " + closer);
        };
    }
}
