import java.util.Arrays;
import java.util.Scanner;

// 모두 정렬한 뒤 마지막 값을 고른다. 느리지만 틀릴 여지가 없어서 Main의 답을 확인하는 데 쓴다.
public class Brute {

    public static void main(String[] args) {
        Scanner scanner = new Scanner(System.in);
        int n = scanner.nextInt();
        int[] values = new int[n];
        for (int i = 0; i < n; i++) {
            values[i] = scanner.nextInt();
        }
        Arrays.sort(values);
        System.out.println(values[n - 1]);
    }
}
