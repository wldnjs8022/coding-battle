import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.StringTokenizer;

// 질문마다 A[l]부터 A[r]까지 직접 더하는 풀이. 맞는 것이 분명해서 테스트 데이터를 교차 검증하는 데 쓴다.
// 시간은 O(N * Q)다. N = Q = 100,000이고 질문이 모두 넓은 구간이면 덧셈이 100억 번 가까이 되어
// 시간 제한 2초를 넘는다(tests/10, 11, 13, 14).
public class Brute {
    public static void main(String[] args) throws IOException {
        BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
        StringTokenizer st = new StringTokenizer(br.readLine());
        int n = Integer.parseInt(st.nextToken());
        int q = Integer.parseInt(st.nextToken());

        long[] a = new long[n + 1];
        st = new StringTokenizer(br.readLine());
        for (int i = 1; i <= n; i++) {
            a[i] = Long.parseLong(st.nextToken());
        }

        StringBuilder out = new StringBuilder();
        for (int k = 0; k < q; k++) {
            st = new StringTokenizer(br.readLine());
            int l = Integer.parseInt(st.nextToken());
            int r = Integer.parseInt(st.nextToken());
            long sum = 0;
            for (int i = l; i <= r; i++) {
                sum += a[i];
            }
            out.append(sum).append('\n');
        }
        System.out.print(out);
    }
}
