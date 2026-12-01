import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.StringTokenizer;

/**
 * 모든 쌍을 직접 확인하는 O(N^2) 풀이. 느리지만 틀릴 곳이 없어서 테스트 데이터를 교차 검증하는 데 쓴다.
 */
public class Brute {

    public static void main(String[] args) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        StringTokenizer tokens = new StringTokenizer(reader.readLine());
        int n = Integer.parseInt(tokens.nextToken());
        long k = Long.parseLong(tokens.nextToken());

        long[] a = new long[n];
        tokens = new StringTokenizer(reader.readLine());
        for (int i = 0; i < n; i++) {
            a[i] = Long.parseLong(tokens.nextToken());
        }

        long pairs = 0;
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                if (a[i] + a[j] == k) {
                    pairs++;
                }
            }
        }
        System.out.println(pairs);
    }
}
