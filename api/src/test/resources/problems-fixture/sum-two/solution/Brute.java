import java.math.BigInteger;
import java.util.Scanner;

// 범위를 따질 필요가 없는 BigInteger로 더한다. Main의 답을 확인하는 데 쓴다.
public class Brute {

    public static void main(String[] args) {
        Scanner scanner = new Scanner(System.in);
        BigInteger a = new BigInteger(scanner.next());
        BigInteger b = new BigInteger(scanner.next());
        System.out.println(a.add(b));
    }
}
