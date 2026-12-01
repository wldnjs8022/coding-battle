import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Map;
import java.util.StringTokenizer;

/**
 * 수열을 왼쪽부터 한 번 훑으면서, 앞에 나온 값의 개수를 해시맵으로 세는 O(N) 풀이.
 */
public class Main {

    public static void main(String[] args) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        StringTokenizer tokens = new StringTokenizer(reader.readLine());
        int n = Integer.parseInt(tokens.nextToken());
        // k - value는 ±30억까지, 답은 약 200억까지 커지므로 int로는 넘친다.
        long k = Long.parseLong(tokens.nextToken());

        Map<Long, Integer> countByValue = new HashMap<>();
        long pairs = 0;
        tokens = new StringTokenizer(reader.readLine());
        for (int j = 0; j < n; j++) {
            long value = Long.parseLong(tokens.nextToken());
            // 맵에는 앞쪽(i < j)의 값만 들어 있어야 하므로, 짝을 먼저 세고 나서 자신을 넣는다.
            pairs += countByValue.getOrDefault(k - value, 0);
            countByValue.merge(value, 1, Integer::sum);
        }
        System.out.println(pairs);
    }
}
