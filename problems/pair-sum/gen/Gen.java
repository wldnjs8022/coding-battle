import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;

/**
 * pair-sum 테스트 입력 생성기. tests/01.in ~ tests/18.in을 모두 다시 쓴다.
 * 테스트마다 시드를 고정해 두었으므로 몇 번을 돌려도 똑같은 파일이 나온다.
 *
 * 다시 만드는 방법 (problems/pair-sum 폴더에서, JDK 21):
 *
 *   java gen/Gen.java tests
 *   for f in tests/*.in; do java solution/Main.java < "$f" > "${f%.in}.out"; done
 *
 * 첫 줄은 입력을 만들고, 둘째 줄은 Main으로 기대 출력을 만든다.
 * 'java 파일.java'는 소스를 메모리에서 컴파일해 바로 실행하므로 .class 파일이 남지 않는다.
 */
public class Gen {

    private static final int MAX_N = 200_000;
    private static final long MAX_A = 1_000_000_000L;
    private static final long MAX_K = 2_000_000_000L;

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            System.err.println("사용법: java gen/Gen.java <tests 폴더>");
            System.exit(1);
        }
        Path testsDir = Path.of(args[0]);
        Files.createDirectories(testsDir);

        // 01, 02: 문제의 예제 1, 2
        write(testsDir, 1, 6, new long[] {1, 5, 3, 3, 5});
        write(testsDir, 2, 0, new long[] {-7, 7, 0, 7});

        // 03 ~ 07: 손으로 만든 작은 경계 케이스
        // N = 1. A[1] + A[1] = K지만 같은 위치를 두 번 쓸 수 없으므로 답은 0
        write(testsDir, 3, 0, new long[] {0});
        // 값과 K가 모두 범위의 끝
        write(testsDir, 4, MAX_K, new long[] {MAX_A, MAX_A});
        write(testsDir, 5, -MAX_K, new long[] {-MAX_A, -MAX_A});
        // K가 홀수. K / 2 = 3을 '같은 값끼리 짝이 되는 값'으로 잘못 다루면 3끼리 짝을 짓는다
        write(testsDir, 6, 7, new long[] {3, 3, 4, 3, -3, 3, 10, 3});
        // 합이 -20억이 되려면 -10억이 두 개 있어야 하는데 하나뿐이라 답은 0
        write(testsDir, 7, -MAX_K,
                new long[] {MAX_A, 999_999_999, -999_999_999, 0, 5, -5, 123_456_789, -MAX_A});

        // 08 ~ 10: Brute로도 금방 확인할 수 있는 중간 크기
        // -10 ~ 10에서 고르게, K는 음수이면서 홀수
        write(testsDir, 8, -5, uniform(new Random(8), 2_000, -10, 10));
        // -1,000 ~ 1,000에서 고르게, K = 0
        write(testsDir, 9, 0, uniform(new Random(9), 5_000, -1_000, 1_000));
        // 전체 범위에서 짝을 심어 둔 무작위 수열
        write(testsDir, 10, 735_912_468, plantedPairs(new Random(10), 50_000, 735_912_468));

        // 11 ~ 18: N = 200,000. 모든 쌍을 확인하는 O(N^2) 풀이는 시간 안에 끝나지 않는다
        // 모두 10억. 답 200,000 x 199,999 / 2 = 19,999,900,000은 int를 넘는다
        write(testsDir, 11, MAX_K, repeated(MAX_N, MAX_A));
        // 10억과 -10억이 100,000개씩. 답 100,000 x 100,000 = 10,000,000,000
        long[] extremes = concat(repeated(MAX_N / 2, MAX_A), repeated(MAX_N / 2, -MAX_A));
        write(testsDir, 12, 0, shuffled(new Random(12), extremes));
        // -3 ~ 3에서 고르게. 같은 값이 아주 많고, 답은 약 28억으로 int를 넘는다
        write(testsDir, 13, 0, uniform(new Random(13), MAX_N, -3, 3));
        // -50 ~ 50에서 고르게, K는 홀수
        write(testsDir, 14, 37, uniform(new Random(14), MAX_N, -50, 50));
        // 전체 범위에서 짝을 심어 둔 무작위 수열. K가 값 하나의 범위(±10억) 밖이다
        write(testsDir, 15, -1_288_463_105, plantedPairs(new Random(15), MAX_N, -1_288_463_105));
        // -10억 80,000개와 그보다 큰 무작위 값 120,000개. 답 80,000 x 79,999 / 2 = 3,199,960,000
        Random random16 = new Random(16);
        long[] minimums = concat(repeated(80_000, -MAX_A), uniform(random16, 120_000, -MAX_A + 1, MAX_A));
        write(testsDir, 16, -MAX_K, shuffled(random16, minimums));
        // 값은 모두 짝수인데 K는 홀수라 답은 0
        write(testsDir, 17, 1_234_567_891, evenValues(new Random(17), MAX_N));
        // 1 ~ 200,000을 섞은 수열. v와 200,001 - v가 짝이라 답은 정확히 100,000
        write(testsDir, 18, MAX_N + 1, shuffled(new Random(18), oneTo(MAX_N)));
    }

    /** 첫째 줄에 "N K", 둘째 줄에 수열을 쓴다. 범위를 벗어나면 생성기 버그이므로 바로 멈춘다. */
    private static void write(Path testsDir, int number, long k, long[] values) throws IOException {
        if (values.length < 1 || values.length > MAX_N || Math.abs(k) > MAX_K) {
            throw new IllegalStateException("test " + number + ": N or K is out of range");
        }
        StringBuilder text = new StringBuilder();
        text.append(values.length).append(' ').append(k).append('\n');
        for (int i = 0; i < values.length; i++) {
            if (Math.abs(values[i]) > MAX_A) {
                throw new IllegalStateException("test " + number + ": value out of range: " + values[i]);
            }
            if (i > 0) {
                text.append(' ');
            }
            text.append(values[i]);
        }
        text.append('\n');
        Files.writeString(testsDir.resolve(String.format("%02d.in", number)), text);
    }

    /** lo 이상 hi 이하에서 고르게 뽑는다. nextInt(bound)는 알고리즘이 명세로 정해져 있어 JDK가 바뀌어도 결과가 같다. */
    private static long between(Random random, long lo, long hi) {
        return lo + random.nextInt(Math.toIntExact(hi - lo + 1));
    }

    private static long[] uniform(Random random, int n, long lo, long hi) {
        long[] values = new long[n];
        for (int i = 0; i < n; i++) {
            values[i] = between(random, lo, hi);
        }
        return values;
    }

    private static long[] repeated(int n, long value) {
        long[] values = new long[n];
        Arrays.fill(values, value);
        return values;
    }

    private static long[] oneTo(int n) {
        long[] values = new long[n];
        for (int i = 0; i < n; i++) {
            values[i] = i + 1;
        }
        return values;
    }

    private static long[] evenValues(Random random, int n) {
        long[] values = uniform(random, n, -MAX_A / 2, MAX_A / 2);
        for (int i = 0; i < n; i++) {
            values[i] *= 2;
        }
        return values;
    }

    /**
     * 값 x를 뽑고, 절반의 확률로 바로 뒤에 짝 k - x를 붙인다(아니면 아무 값이나). 다 채운 뒤 섞는다.
     * x는 k - x도 값의 범위 안에 들어오는 구간에서만 뽑는다.
     */
    private static long[] plantedPairs(Random random, int n, long k) {
        long lo = Math.max(-MAX_A, k - MAX_A);
        long hi = Math.min(MAX_A, k + MAX_A);
        long[] values = new long[n];
        int i = 0;
        while (i < n) {
            long x = between(random, lo, hi);
            values[i++] = x;
            if (i < n) {
                values[i++] = random.nextBoolean() ? k - x : between(random, -MAX_A, MAX_A);
            }
        }
        return shuffled(random, values);
    }

    private static long[] concat(long[] first, long[] second) {
        long[] values = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, values, first.length, second.length);
        return values;
    }

    /** Fisher-Yates 셔플. 받은 배열을 제자리에서 섞고 그 배열을 그대로 돌려준다. */
    private static long[] shuffled(Random random, long[] values) {
        for (int i = values.length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            long tmp = values[i];
            values[i] = values[j];
            values[j] = tmp;
        }
        return values;
    }
}
