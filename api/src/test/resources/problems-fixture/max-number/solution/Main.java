import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.StringTokenizer;

public class Main {

    public static void main(String[] args) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        int n = Integer.parseInt(reader.readLine().trim());
        StringTokenizer tokens = new StringTokenizer(reader.readLine());
        int max = Integer.parseInt(tokens.nextToken());
        for (int i = 1; i < n; i++) {
            max = Math.max(max, Integer.parseInt(tokens.nextToken()));
        }
        System.out.println(max);
    }
}
