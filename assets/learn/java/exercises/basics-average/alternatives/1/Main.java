import java.util.Arrays;

public class Main {
    static double average(int... values) {
        return Arrays.stream(values).average().orElse(0.0);
    }

    public static void main(String[] args) {
    }
}
