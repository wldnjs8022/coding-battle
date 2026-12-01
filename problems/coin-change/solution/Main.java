import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.Arrays;
import java.util.StringTokenizer;

public class Main {

    public static void main(String[] args) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        StringTokenizer tokens = new StringTokenizer(reader.readLine());
        int n = Integer.parseInt(tokens.nextToken());
        int m = Integer.parseInt(tokens.nextToken());
        int[] coins = new int[n];
        tokens = new StringTokenizer(reader.readLine());
        for (int i = 0; i < n; i++) {
            coins[i] = Integer.parseInt(tokens.nextToken());
        }

        // minCoins[x]: 합 x를 맞추는 데 필요한 동전 개수의 최솟값.
        // 동전 가치는 1 이상이라 개수는 많아야 M개이므로, M + 1을 '맞출 수 없음' 표시로 쓴다.
        // Integer.MAX_VALUE를 쓰면 + 1을 할 때 넘쳐서 음수가 된다.
        int unreachable = m + 1;
        int[] minCoins = new int[m + 1];
        Arrays.fill(minCoins, unreachable);
        minCoins[0] = 0;

        for (int x = 1; x <= m; x++) {
            for (int coin : coins) {
                // 마지막에 coin을 냈다면 나머지는 합 x - coin을 맞추는 방법이고, 그 값은 이미 구해져 있다.
                if (coin <= x) {
                    minCoins[x] = Math.min(minCoins[x], minCoins[x - coin] + 1);
                }
            }
        }

        System.out.println(minCoins[m] == unreachable ? -1 : minCoins[m]);
    }
}
