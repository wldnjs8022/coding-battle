import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.StringTokenizer;
import java.util.concurrent.FutureTask;

// 느리지만 확실한 풀이. 마지막에 낼 동전을 하나씩 모두 시도하는 재귀이고, 구한 값을 기록하지 않는다.
// 같은 합을 셀 수 없이 다시 계산하므로 M이 조금만 커져도 지수 시간이 걸린다.
// 작은 입력에서 Main의 답을 교차 검증할 때만 쓴다.
public class Brute {

    private static final int IMPOSSIBLE = Integer.MAX_VALUE;

    // 가치 1짜리 동전만 쓰면 재귀가 M단계(최대 100,000)까지 깊어지므로 스택을 넉넉히 잡는다.
    private static final long STACK_BYTES = 256L * 1024 * 1024;

    private static int[] coins;

    public static void main(String[] args) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        StringTokenizer tokens = new StringTokenizer(reader.readLine());
        int n = Integer.parseInt(tokens.nextToken());
        int m = Integer.parseInt(tokens.nextToken());
        coins = new int[n];
        tokens = new StringTokenizer(reader.readLine());
        for (int i = 0; i < n; i++) {
            coins[i] = Integer.parseInt(tokens.nextToken());
        }

        FutureTask<Integer> task = new FutureTask<>(() -> minCoins(m));
        new Thread(null, task, "brute", STACK_BYTES).start();
        // 재귀 도중 오류가 나면 get()이 예외를 다시 던지므로, 잘못된 답을 출력하지 않고 실패한다.
        int answer = task.get();
        System.out.println(answer == IMPOSSIBLE ? -1 : answer);
    }

    // 합 remaining을 맞추는 데 필요한 동전 개수의 최솟값. 맞출 수 없으면 IMPOSSIBLE.
    private static int minCoins(int remaining) {
        if (remaining == 0) {
            return 0;
        }
        int best = IMPOSSIBLE;
        for (int coin : coins) {
            if (coin <= remaining) {
                int rest = minCoins(remaining - coin);
                if (rest != IMPOSSIBLE) {
                    best = Math.min(best, rest + 1);
                }
            }
        }
        return best;
    }
}
