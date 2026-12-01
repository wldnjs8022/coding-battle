import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

// coin-change(동전 최소 개수) 테스트 입력 생성기. tests/의 .in 파일을 모두 다시 쓴다.
// 테스트마다 시드를 고정해 두어서 몇 번을 돌려도 같은 파일이 나온다.
//
// 저장소 루트에서 아래 두 명령을 순서대로 실행한다. 소스 파일을 바로 실행하는 방식(java Xxx.java)이라
// 저장소에 .class 파일이 남지 않는다.
//   1) 입력 다시 만들기
//      java problems/coin-change/gen/Gen.java problems/coin-change/tests
//   2) 출력 다시 만들기 (정답 풀이 Main으로)
//      for f in problems/coin-change/tests/*.in; do java problems/coin-change/solution/Main.java < "$f" > "${f%.in}.out"; done
public class Gen {

    private static final int MAX_N = 100;
    private static final int MAX_M = 100_000;
    private static final int MAX_COIN = 100_000;

    public static void main(String[] args) throws IOException {
        Path testsDir = Path.of(args.length > 0 ? args[0] : "problems/coin-change/tests");
        Files.createDirectories(testsDir);
        List<String> inputs = new ArrayList<>();

        // 01, 02: problem.md의 예제 1, 2와 똑같아야 한다.
        // 01: 큰 동전부터 고르면 4 + 1 + 1로 3개지만 3 + 3이면 2개다.
        inputs.add(input(6, 1, 3, 4));
        // 02: 동전이 모두 짝수라 홀수인 합은 맞출 수 없다. 답 -1
        inputs.add(input(7, 4, 2));

        // 03: N, M, 가치가 모두 최솟값이다. 답 0
        inputs.add(input(0, 1));
        // 04: 답 1
        inputs.add(input(1, 1));
        // 05: N이 최대이고 모든 동전이 M보다 크지만, M = 0이면 답은 0이다.
        inputs.add(input(0, distinct(new Random(5), MAX_N, 1, MAX_COIN)));

        // 06: N이 최대이고 모든 동전이 M보다 크다. 답 -1
        inputs.add(input(50_000, distinct(new Random(6), MAX_N, 50_001, MAX_COIN)));
        // 07: 100,000짜리는 M보다 커서 못 쓰고 1짜리만 99,999개 쓴다. 답이 M과 같다.
        inputs.add(input(99_999, MAX_COIN, 1));

        // 08~10: 동전이 한 종류
        // 08: 1짜리만 있다. 답이 M과 같고, 나올 수 있는 가장 큰 답(100,000)이다.
        inputs.add(input(MAX_M, 1));
        // 09: 100,000은 3의 배수가 아니다. 답 -1
        inputs.add(input(MAX_M, 3));
        // 10: 가장 큰 동전 하나가 곧 M이다. 답 1
        inputs.add(input(MAX_M, MAX_COIN));

        // 11: 큰 동전부터 고르면 50,000 하나와 1짜리 49,998개로 49,999개지만, 49,999 두 개면 된다.
        inputs.add(input(99_998, 50_000, 1, 49_999));

        // 12: N이 최대이고 동전이 모두 짝수인데 M이 홀수다. 답 -1
        inputs.add(input(99_999, multiply(distinct(new Random(12), MAX_N, 1, MAX_COIN / 2), 2)));

        // 13: 동전 가치의 최대공약수가 1이어도 못 맞추는 합이 있다. 5와 7로는 23을 맞출 수 없다.
        inputs.add(input(23, 7, 5));

        // 14~15: 작은 무작위 입력. 느린 풀이(Brute)로도 몇 초 안에 검증할 수 있는 크기다.
        // 14: 동전은 14 8 13 2 10이다. 큰 동전부터 고르면 14 + 14 + 10 + 2로 4개지만 14 + 13 + 13이면 3개다.
        //     이런 경우가 나오도록 시드를 3으로 골랐다.
        inputs.add(input(40, distinct(new Random(3), 5, 2, 15)));
        inputs.add(input(500, distinct(new Random(15), 6, 30, 120)));

        // 16: 중간 크기. 기록 없는 재귀(Brute)는 시간 제한(2초) 안에 끝나지 않는다.
        inputs.add(input(1_000, distinct(new Random(16), 10, 1, 50)));

        // 17~19: N = 100, M = 100,000
        inputs.add(input(MAX_M, distinct(new Random(17), MAX_N, 1, MAX_COIN)));
        // 18: 동전이 모두 1,000보다 작아서 100개가 넘게 필요하다.
        inputs.add(input(MAX_M, distinct(new Random(18), MAX_N, 2, 999)));
        // 19: 1부터 100까지가 모두 있다. 답 1,000
        inputs.add(input(MAX_M, distinct(new Random(19), MAX_N, 1, 100)));

        // 20: 6, 10, 15로는 맞출 수 없는 작은 합이 여럿 있다. 큰 동전부터 고르면 나머지 3에서 막히지만
        //     15 × 6,665 + 6 × 4 = 99,999로 6,669개면 된다.
        inputs.add(input(99_999, 15, 10, 6));

        for (int i = 0; i < inputs.size(); i++) {
            Path file = testsDir.resolve(String.format(Locale.ROOT, "%02d.in", i + 1));
            Files.writeString(file, inputs.get(i), StandardCharsets.UTF_8);
        }
        System.out.println(inputs.size() + " input files written to " + testsDir);
    }

    // 합 m과 동전 가치들로 입력 파일 내용을 만든다. 첫째 줄의 N은 동전 개수다.
    private static String input(int m, int... coins) {
        StringBuilder sb = new StringBuilder();
        sb.append(coins.length).append(' ').append(m).append('\n');
        for (int i = 0; i < coins.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(coins[i]);
        }
        return sb.append('\n').toString();
    }

    // [low, high] 범위에서 서로 다른 정수 count개를 무작위 순서로 고른다.
    private static int[] distinct(Random random, int count, int low, int high) {
        int rangeSize = high - low + 1;
        if (count > rangeSize) {
            throw new IllegalArgumentException(count + " distinct values do not fit in [" + low + ", " + high + "]");
        }
        boolean[] used = new boolean[rangeSize];
        int[] values = new int[count];
        int filled = 0;
        while (filled < count) {
            int value = low + random.nextInt(rangeSize);
            if (!used[value - low]) {
                used[value - low] = true;
                values[filled++] = value;
            }
        }
        return values;
    }

    private static int[] multiply(int[] values, int factor) {
        int[] result = new int[values.length];
        for (int i = 0; i < values.length; i++) {
            result[i] = values[i] * factor;
        }
        return result;
    }
}
