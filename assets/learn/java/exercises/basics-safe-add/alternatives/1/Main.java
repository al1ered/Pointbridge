public class Main {
    static int safeAdd(int a, int b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException overflow) {
            return a > 0 ? Integer.MAX_VALUE : Integer.MIN_VALUE;
        }
    }

    public static void main(String[] args) {
    }
}
