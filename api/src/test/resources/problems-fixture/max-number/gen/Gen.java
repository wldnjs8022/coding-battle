// tests/*.in을 모두 다시 만든다. 시드가 고정이라 몇 번을 돌려도 같은 파일이 나온다.
// 01, 02는 problem.md의 예제 1, 2와 같아야 한다.
//
// 이 문제 폴더(max-number/)에서 차례로 실행한다:
//   java gen/Gen.java tests
//   for f in tests/*.in; do java solution/Main.java < "$f" > "${f%.in}.out"; done

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

public class Gen {

    private static final int LIMIT = 1_000_000_000;

    public static void main(String[] args) throws IOException {
        Path tests = Path.of(args.length > 0 ? args[0] : "tests");
        Files.createDirectories(tests);

        write(tests, "01", new int[] {3, 1, 4, 1, 5});
        write(tests, "02", new int[] {-7, -3, -10});
        write(tests, "03", new int[] {-LIMIT});

        Random random = new Random(20261201L);
        int[] values = new int[100];
        for (int i = 0; i < values.length; i++) {
            values[i] = random.nextInt(2 * LIMIT + 1) - LIMIT;
        }
        write(tests, "04", values);
    }

    private static void write(Path tests, String name, int[] values) throws IOException {
        StringBuilder text = new StringBuilder();
        text.append(values.length).append('\n');
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                text.append(' ');
            }
            text.append(values[i]);
        }
        text.append('\n');
        Files.writeString(tests.resolve(name + ".in"), text, StandardCharsets.UTF_8);
    }
}
