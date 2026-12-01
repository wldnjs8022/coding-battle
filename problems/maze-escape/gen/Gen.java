import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;

// 미로 탈출(maze-escape) 테스트 입력 생성기. 시드가 고정되어 있어서 몇 번을 돌려도 같은 파일이 나온다.
//
// problems/maze-escape 폴더에서 아래 두 명령을 차례로 실행한다.
//   1) 입력 다시 만들기 (tests/01.in ~ tests/17.in을 덮어쓴다)
//      java gen/Gen.java tests
//   2) 정답 풀이로 출력 다시 만들기
//      for f in tests/*.in; do java -Xmx192m solution/Main.java < "$f" > "${f%.in}.out"; done
//
// 번호  크기         답      내용
// 01    5 x 6        19      예제 1
// 02    4 x 5        -1      예제 2. 대각선으로 이어진 벽은 지나갈 수 없다
// 03    2 x 2        2       벽 없음
// 04    2 x 2        2       벽 하나
// 05    2 x 2        -1      막힘
// 06    2 x 1000     1234    벽이 위아래 행에 번갈아 있어서 위로 올라가는 이동도 필요하다
// 07    1000 x 2     1258    06처럼 만든 미로의 행과 열을 바꿔 세로로 세운 모양. 왼쪽으로 가는 이동도 필요하다
// 08    1000 x 2     -1      07처럼 만들고 750, 751행에 벽 두 개를 대각선으로 놓아 막음
// 09    100 x 100    236     무작위, 벽 35%
// 10    200 x 201    20299   세로로 구불구불한 한 줄 통로
// 11    300 x 700    1234    무작위, 벽 38%
// 12    1000 x 1000  1998    벽 없음
// 13    1000 x 1000  499500  가로로 구불구불한 한 줄 통로. 경로가 칸의 절반쯤을 지나서 재귀로 풀면 스택이 넘친다
// 14    1000 x 1000  2010    무작위, 벽 30%
// 15    1000 x 1000  -1      무작위, 벽 30%. r + c = 1500인 칸을 모두 벽으로 만들어 양쪽을 나눔
// 16    1000 x 1000  -1      무작위, 벽 30%. 도착 칸이 59칸짜리 막힌 공간에 갇혀 있음
// 17    1000 x 1000  2402    무작위, 벽 38%
public class Gen {

    static final String EXAMPLE_1 = """
            5 6
            .#....
            .#.##.
            .#..#.
            .##.#.
            ....#.
            """;

    static final String EXAMPLE_2 = """
            4 5
            ...#.
            ..#..
            .#...
            #....
            """;

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            System.err.println("사용법: java gen/Gen.java <tests 폴더>");
            System.exit(1);
        }
        Path testsDir = Path.of(args[0]);
        Files.createDirectories(testsDir);

        write(testsDir, "01", EXAMPLE_1);
        write(testsDir, "02", EXAMPLE_2);
        write(testsDir, "03", "2 2\n..\n..\n");
        write(testsDir, "04", "2 2\n.#\n..\n");
        write(testsDir, "05", "2 2\n.#\n#.\n");
        write(testsDir, "06", toInput(zigzag(1000, 6L)));
        write(testsDir, "07", toInput(transpose(zigzag(1000, 7L))));
        write(testsDir, "08", toInput(withDiagonalCut(transpose(zigzag(1000, 8L)), 750)));
        write(testsDir, "09", toInput(randomGrid(100, 100, 35, 11L)));
        write(testsDir, "10", toInput(transpose(serpentine(201, 200))));
        write(testsDir, "11", toInput(randomGrid(300, 700, 38, 27L)));
        write(testsDir, "12", toInput(openGrid(1000, 1000)));
        write(testsDir, "13", toInput(serpentine(1000, 1000)));
        write(testsDir, "14", toInput(randomGrid(1000, 1000, 30, 14L)));
        write(testsDir, "15", toInput(withDiagonalWall(randomGrid(1000, 1000, 30, 8L), 1500)));
        write(testsDir, "16", toInput(randomGrid(1000, 1000, 30, 22L)));
        write(testsDir, "17", toInput(randomGrid(1000, 1000, 38, 24L)));
    }

    static char[][] openGrid(int rows, int cols) {
        char[][] grid = new char[rows][cols];
        for (char[] row : grid) {
            Arrays.fill(row, '.');
        }
        return grid;
    }

    /** 각 칸이 wallPercent% 확률로 벽이다. 출발 칸과 도착 칸은 항상 빈칸으로 둔다. */
    static char[][] randomGrid(int rows, int cols, int wallPercent, long seed) {
        Random random = new Random(seed);
        char[][] grid = new char[rows][cols];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                grid[r][c] = random.nextInt(100) < wallPercent ? '#' : '.';
            }
        }
        grid[0][0] = '.';
        grid[rows - 1][cols - 1] = '.';
        return grid;
    }

    /**
     * 짝수 행은 모두 빈칸이고, 홀수 행은 벽인데 오른쪽 끝과 왼쪽 끝에 번갈아 구멍이 하나씩 있다.
     * 그래서 길이 한 줄로 이어지며 좌우로 오간다.
     */
    static char[][] serpentine(int rows, int cols) {
        char[][] grid = new char[rows][cols];
        for (int r = 0; r < rows; r++) {
            if (r % 2 == 0) {
                Arrays.fill(grid[r], '.');
            } else {
                Arrays.fill(grid[r], '#');
                int gap = (r / 2) % 2 == 0 ? cols - 1 : 0;
                grid[r][gap] = '.';
            }
        }
        // 행 수가 짝수면 마지막 행이 벽 행이 되므로 도착 칸을 따로 열어 바로 위 통로와 잇는다.
        grid[rows - 1][cols - 1] = '.';
        return grid;
    }

    /**
     * 2행짜리 미로. 벽을 위 행과 아래 행에 번갈아 두어 경로가 계속 위아래로 오가게 한다.
     * 벽이 있는 열끼리 붙어 있으면 대각선으로 막힐 수 있어서, 바로 앞 열이 비어 있을 때만 벽을 둔다.
     */
    static char[][] zigzag(int cols, long seed) {
        Random random = new Random(seed);
        char[][] grid = openGrid(2, cols);
        int wallRow = 1;
        for (int c = 1; c < cols - 1; c++) {
            boolean previousColumnOpen = grid[0][c - 1] == '.' && grid[1][c - 1] == '.';
            if (previousColumnOpen && random.nextInt(3) == 0) {
                grid[wallRow][c] = '#';
                wallRow = 1 - wallRow;
            }
        }
        return grid;
    }

    /**
     * 2열짜리 미로의 row행과 row + 1행에 벽 두 개를 대각선으로 놓는다.
     * 상하좌우 이동으로는 그 사이를 지나갈 수 없다.
     */
    static char[][] withDiagonalCut(char[][] grid, int row) {
        grid[row][0] = '.';
        grid[row][1] = '#';
        grid[row + 1][0] = '#';
        grid[row + 1][1] = '.';
        return grid;
    }

    /**
     * r + c == sum인 칸을 모두 벽으로 만든다.
     * 상하좌우로 한 번 움직일 때마다 r + c가 1씩 바뀌므로 이 줄을 건너뛸 수 없다.
     */
    static char[][] withDiagonalWall(char[][] grid, int sum) {
        for (int r = 0; r < grid.length; r++) {
            int c = sum - r;
            if (c >= 0 && c < grid[r].length) {
                grid[r][c] = '#';
            }
        }
        return grid;
    }

    static char[][] transpose(char[][] grid) {
        char[][] result = new char[grid[0].length][grid.length];
        for (int r = 0; r < grid.length; r++) {
            for (int c = 0; c < grid[r].length; c++) {
                result[c][r] = grid[r][c];
            }
        }
        return result;
    }

    static String toInput(char[][] grid) {
        StringBuilder sb = new StringBuilder();
        sb.append(grid.length).append(' ').append(grid[0].length).append('\n');
        for (char[] row : grid) {
            sb.append(row).append('\n');
        }
        return sb.toString();
    }

    static void write(Path testsDir, String name, String content) throws IOException {
        Files.writeString(testsDir.resolve(name + ".in"), content);
        System.out.println(name + ".in  " + content.substring(0, content.indexOf('\n')));
    }
}
