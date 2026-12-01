import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;

// range-sum의 테스트 입력 tests/*.in을 모두 다시 쓴다.
// 테스트마다 시드를 고정해 두어서 몇 번을 돌려도 똑같은 파일이 나온다.
//
// 다시 만드는 방법 (problems/range-sum 폴더에서 차례로 실행한다):
//   java gen/Gen.java tests
//   for f in tests/*.in; do java -Xmx192m solution/Main.java < "$f" > "${f%.in}.out"; done
//
// 첫 줄은 입력(.in)을, 둘째 줄은 정답 풀이 Main으로 출력(.out)을 만든다.
// java에 .java 파일을 바로 넘기면 메모리 안에서 컴파일해 실행하므로 저장소에 .class 파일이 생기지 않는다.
public class Gen {

    private static final int MAX_N = 100_000;
    private static final int MAX_Q = 100_000;
    private static final int MAX_ABS = 1_000_000_000;

    private static int writtenFiles = 0;

    public static void main(String[] args) throws IOException {
        Path testsDir = Path.of(args.length > 0 ? args[0] : "tests");
        Files.createDirectories(testsDir);

        // 01, 02는 problem.md의 예제 1, 2와 한 글자도 다르지 않아야 한다.
        writeText(testsDir, 1, """
                5 4
                3 1 4 1 5
                1 3
                2 5
                4 4
                1 5
                """);
        writeText(testsDir, 2, """
                6 4
                1000000000 1000000000 1000000000 -1000000000 -1000000000 -1000000000
                1 3
                4 6
                2 5
                6 6
                """);

        // 03: 가장 작은 입력 (N = 1, Q = 1)
        write(testsDir, 3, new int[] {-MAX_ABS}, new int[][] {{1, 1}});

        // 04: N = 1인데 질문은 최대 개수
        write(testsDir, 4, new int[] {MAX_ABS}, fullRanges(1, MAX_Q));

        // 05: N = 10에서 나올 수 있는 (l, r) 55가지를 모두 묻는다
        write(testsDir, 5, randomValues(new Random(5), 10, -9, 9), allPairs(10));

        // 06: 구간 합이 int의 경계(2^31 - 1, 2^31, -2^31, -2^31 - 1)와 ±2^32에 정확히 걸리도록 고른 수열.
        // (l, r) 210가지를 모두 물어서 int로 더하면 틀리는 답이 반드시 나오게 한다.
        int[] boundary = {
                MAX_ABS, MAX_ABS, 147_483_647, 1, MAX_ABS,           // [1, 3] = 2^31 - 1, [1, 4] = 2^31
                -MAX_ABS, -MAX_ABS, -147_483_648, -1, -MAX_ABS,      // [6, 8] = -2^31, [6, 9] = -2^31 - 1
                MAX_ABS, MAX_ABS, MAX_ABS, MAX_ABS, 294_967_296,     // [11, 15] = 2^32
                -MAX_ABS, -MAX_ABS, -MAX_ABS, -MAX_ABS, -294_967_296 // [16, 20] = -2^32
        };
        write(testsDir, 6, boundary, allPairs(boundary.length));

        // 07: 중간 크기 무작위
        Random random = new Random(7);
        write(testsDir, 7, randomValues(random, 1_000, -MAX_ABS, MAX_ABS), randomRanges(random, 1_000, 1_000));

        // 08: 모든 수가 1,000,000,000 아니면 -1,000,000,000이라 구간 합이 양쪽으로 int 범위를 자주 넘는다
        random = new Random(8);
        write(testsDir, 8, randomSigns(random, 5_000), randomRanges(random, 5_000, 5_000));

        // 09: 최대 크기, 모든 질문이 l = r
        random = new Random(9);
        write(testsDir, 9, randomValues(random, MAX_N, -MAX_ABS, MAX_ABS), pointRanges(random, MAX_N, MAX_Q));

        // 10, 11: 최대 크기, 모든 질문이 [1, N]. 답이 10^14와 -10^14로 나올 수 있는 가장 큰 값과 가장 작은 값이다.
        // 질문마다 직접 더하면 덧셈이 100억 번이라 O(N * Q) 풀이는 여기서 시간 제한을 넘는다.
        write(testsDir, 10, filled(MAX_N, MAX_ABS), fullRanges(MAX_N, MAX_Q));
        write(testsDir, 11, filled(MAX_N, -MAX_ABS), fullRanges(MAX_N, MAX_Q));

        // 12: 최대 크기 무작위
        random = new Random(12);
        write(testsDir, 12, randomValues(random, MAX_N, -MAX_ABS, MAX_ABS), randomRanges(random, MAX_N, MAX_Q));

        // 13, 14: 최대 크기, 0 이상인 수만 / 0 이하인 수만 두고 길이가 거의 N인 구간만 묻는다
        random = new Random(13);
        write(testsDir, 13, randomValues(random, MAX_N, 0, MAX_ABS), wideRanges(random, MAX_N, MAX_Q, 1_000));
        random = new Random(14);
        write(testsDir, 14, randomValues(random, MAX_N, -MAX_ABS, 0), wideRanges(random, MAX_N, MAX_Q, 1_000));

        // 15: 최대 크기, 작은 수와 짧은 구간
        random = new Random(15);
        write(testsDir, 15, randomValues(random, MAX_N, -5, 5), shortRanges(random, MAX_N, MAX_Q, 20));

        // 16: 최대 크기, 수열의 양 끝에 붙은 구간 ([1, N], [1, r], [l, N], [1, 1], [N, N])
        random = new Random(16);
        write(testsDir, 16, randomValues(random, MAX_N, -MAX_ABS, MAX_ABS), edgeRanges(random, MAX_N, MAX_Q));

        // 17: N은 최대, 질문은 [1, N] 하나
        random = new Random(17);
        write(testsDir, 17, randomValues(random, MAX_N, -MAX_ABS, MAX_ABS), fullRanges(MAX_N, 1));

        System.out.println(testsDir + " 폴더에 입력 파일 " + writtenFiles + "개를 다시 썼다.");
    }

    private static int[] filled(int n, int value) {
        int[] a = new int[n];
        Arrays.fill(a, value);
        return a;
    }

    /** min 이상 max 이하의 수 n개 */
    private static int[] randomValues(Random random, int n, int min, int max) {
        int[] a = new int[n];
        for (int i = 0; i < n; i++) {
            a[i] = min + random.nextInt(max - min + 1);
        }
        return a;
    }

    private static int[] randomSigns(Random random, int n) {
        int[] a = new int[n];
        for (int i = 0; i < n; i++) {
            a[i] = random.nextBoolean() ? MAX_ABS : -MAX_ABS;
        }
        return a;
    }

    // 아래 메서드들은 질문을 {l, r} 배열로 만든다. 위치는 1부터 센다.

    private static int[][] allPairs(int n) {
        int[][] queries = new int[n * (n + 1) / 2][];
        int k = 0;
        for (int l = 1; l <= n; l++) {
            for (int r = l; r <= n; r++) {
                queries[k++] = new int[] {l, r};
            }
        }
        return queries;
    }

    private static int[][] fullRanges(int n, int q) {
        int[][] queries = new int[q][];
        for (int i = 0; i < q; i++) {
            queries[i] = new int[] {1, n};
        }
        return queries;
    }

    private static int[][] randomRanges(Random random, int n, int q) {
        int[][] queries = new int[q][];
        for (int i = 0; i < q; i++) {
            int x = 1 + random.nextInt(n);
            int y = 1 + random.nextInt(n);
            queries[i] = new int[] {Math.min(x, y), Math.max(x, y)};
        }
        return queries;
    }

    private static int[][] pointRanges(Random random, int n, int q) {
        int[][] queries = new int[q][];
        for (int i = 0; i < q; i++) {
            int p = 1 + random.nextInt(n);
            queries[i] = new int[] {p, p};
        }
        return queries;
    }

    /** l은 앞쪽 margin칸에서, r은 뒤쪽 margin칸에서 고른다. */
    private static int[][] wideRanges(Random random, int n, int q, int margin) {
        int[][] queries = new int[q][];
        for (int i = 0; i < q; i++) {
            int l = 1 + random.nextInt(margin);
            int r = n - random.nextInt(margin);
            queries[i] = new int[] {l, r};
        }
        return queries;
    }

    /** 길이가 maxLength 이하인 구간. 수열 끝에 걸리면 r을 N에서 자른다. */
    private static int[][] shortRanges(Random random, int n, int q, int maxLength) {
        int[][] queries = new int[q][];
        for (int i = 0; i < q; i++) {
            int l = 1 + random.nextInt(n);
            int r = Math.min(n, l + random.nextInt(maxLength));
            queries[i] = new int[] {l, r};
        }
        return queries;
    }

    private static int[][] edgeRanges(Random random, int n, int q) {
        int[][] queries = new int[q][];
        for (int i = 0; i < q; i++) {
            int p = 1 + random.nextInt(n);
            queries[i] = switch (random.nextInt(5)) {
                case 0 -> new int[] {1, n};
                case 1 -> new int[] {1, p};
                case 2 -> new int[] {p, n};
                case 3 -> new int[] {1, 1};
                default -> new int[] {n, n};
            };
        }
        return queries;
    }

    private static void write(Path testsDir, int number, int[] a, int[][] queries) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append(a.length).append(' ').append(queries.length).append('\n');
        for (int i = 0; i < a.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(a[i]);
        }
        sb.append('\n');
        for (int[] query : queries) {
            sb.append(query[0]).append(' ').append(query[1]).append('\n');
        }
        writeText(testsDir, number, sb.toString());
    }

    private static void writeText(Path testsDir, int number, String content) throws IOException {
        String fileName = (number < 10 ? "0" : "") + number + ".in";
        Files.writeString(testsDir.resolve(fileName), content);
        writtenFiles++;
    }
}
