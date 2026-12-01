import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Queue;
import java.util.StringTokenizer;

public class Main {

    // 위, 아래, 왼쪽, 오른쪽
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
        System.out.println(minMoves(maze, rows, cols));
    }

    /**
     * 출발 칸에서 BFS로 퍼져 나가며 각 칸까지의 최소 이동 횟수를 구한다. 도착 칸에 갈 수 없으면 -1.
     * 경로가 50만 칸 가까이 될 수 있어서 재귀 대신 큐와 반복문으로 탐색한다.
     */
    static int minMoves(char[][] maze, int rows, int cols) {
        int[][] dist = new int[rows][cols];
        for (int[] row : dist) {
            Arrays.fill(row, -1); // -1: 아직 닿지 않은 칸
        }
        Queue<int[]> queue = new ArrayDeque<>();
        dist[0][0] = 0;
        queue.offer(new int[] {0, 0});

        while (!queue.isEmpty()) {
            int[] cell = queue.poll();
            int r = cell[0];
            int c = cell[1];
            for (int d = 0; d < 4; d++) {
                int nr = r + DR[d];
                int nc = c + DC[d];
                if (nr < 0 || nr >= rows || nc < 0 || nc >= cols) {
                    continue;
                }
                if (maze[nr][nc] == '#' || dist[nr][nc] != -1) {
                    continue;
                }
                // 큐에 넣는 순간 거리를 적어 둬야 같은 칸이 큐에 여러 번 들어가지 않는다.
                dist[nr][nc] = dist[r][c] + 1;
                queue.offer(new int[] {nr, nc});
            }
        }
        // 도착 칸에 끝내 닿지 못했다면 처음 채운 -1이 그대로 남아 있다.
        return dist[rows - 1][cols - 1];
    }
}
