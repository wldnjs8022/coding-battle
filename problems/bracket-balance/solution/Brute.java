import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;

/**
 * 느리지만 확실한 풀이. 붙어 있는 짝 "()", "[]", "{}"를 더 지울 것이 없을 때까지 지우고,
 * 모두 지워져 빈 문자열이 되면 YES다. 깊게 중첩된 문자열은 한 바퀴에 짝이 몇 개밖에 지워지지 않아서
 * 길이 N에 대해 O(N^2)이 걸린다. 테스트 데이터를 Main과 교차 검증하는 데 쓴다.
 */
public class Brute {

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

    static boolean isBalanced(String s) {
        String current = s;
        while (true) {
            String next = current.replace("()", "").replace("[]", "").replace("{}", "");
            if (next.equals(current)) {
                return current.isEmpty();
            }
            current = next;
        }
    }
}
