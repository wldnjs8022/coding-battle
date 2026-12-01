// tests/*.in을 모두 다시 만든다. 시드가 고정이라 몇 번을 돌려도 같은 파일이 나온다.
// 01, 02는 problem.md의 예제 1, 2와 같아야 한다.
//
// 이 문제 폴더(sum-two/)에서 차례로 실행한다:
//   java gen/Gen.java tests
//   for f in tests/*.in; do java solution/Main.java < "$f" > "${f%.in}.out"; done

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

public class Gen {

    private static final long LIMIT = 1_000_000_000_000_000_000L;

    public static void main(String[] args) throws IOException {
        Path tests = Path.of(args.length > 0 ? args[0] : "tests");
        Files.createDirectories(tests);

        write(tests, "01", 3, 5);
        write(tests, "02", -LIMIT, LIMIT - 1);
        write(tests, "03", LIMIT, LIMIT);

        Random random = new Random(20261201L);
        write(tests, "04", randomValue(random), randomValue(random));
    }

    private static long randomValue(Random random) {
        return Math.floorMod(random.nextLong(), 2 * LIMIT + 1) - LIMIT;
    }

    private static void write(Path tests, String name, long a, long b) throws IOException {
        Files.writeString(tests.resolve(name + ".in"), a + " " + b + "\n", StandardCharsets.UTF_8);
    }
}
