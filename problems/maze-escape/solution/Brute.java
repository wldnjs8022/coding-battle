import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.Arrays;
import java.util.StringTokenizer;

/**
 * 느리지만 확실한 풀이. 테스트 데이터를 교차 검증하는 데 쓴다.
 *
 * 벨만-포드처럼 모든 빈칸을 차례로 돌며 "이웃 칸의 거리 + 1"이 지금 거리보다 작으면 그 값으로 줄인다.
 * 한 바퀴를 다 돌 동안 줄어든 칸이 하나도 없으면 모든 거리가 최솟값에 도달한 것이다.
 * 한 바퀴에 O(R * C)인데, 통로가 구불구불하면 바퀴 수도 R * C에 비례해 늘어나서 큰 입력에서는 시간 초과가 난다.
 */
public class Brute {

    private static final int INF = Integer.MAX_VALUE;
    private static final int[] DR = {-1, 1, 0, 0};
    private static final int[] DC = {0, 0, -1, 1};

    public static void main(String[] args) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        StringTokenizer tokenizer = new StringTokenizer(reader.readLine());
        int rows = Integer.parseInt(tokenizer.nextToken());
        int cols = Integer.parseInt(tokenizer.nextToken());
        char[][] maze = new char[rows][];
        for (int r = 0; r < rows; r++) {
            maze[r] = reader.readLine().toCharArray();
        }

        int[][] dist = new int[rows][cols];
        for (int[] row : dist) {
            Arrays.fill(row, INF);
        }
        dist[0][0] = 0;

        boolean changed = true;
        while (changed) {
            changed = false;
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    if (maze[r][c] == '#') {
                        continue;
                    }
                    for (int d = 0; d < 4; d++) {
                        int nr = r + DR[d];
                        int nc = c + DC[d];
                        if (nr < 0 || nr >= rows || nc < 0 || nc >= cols || maze[nr][nc] == '#') {
                            continue;
                        }
                        if (dist[nr][nc] != INF && dist[nr][nc] + 1 < dist[r][c]) {
                            dist[r][c] = dist[nr][nc] + 1;
                            changed = true;
                        }
                    }
                }
            }
        }

        int goal = dist[rows - 1][cols - 1];
        System.out.println(goal == INF ? -1 : goal);
    }
}
