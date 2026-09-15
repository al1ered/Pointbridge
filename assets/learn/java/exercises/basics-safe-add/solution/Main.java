public class Main {
    static int safeAdd(int a, int b) {
        long sum = (long) a + b;
        if (sum > Integer.MAX_VALUE) return Integer.MAX_VALUE;
        if (sum < Integer.MIN_VALUE) return Integer.MIN_VALUE;
        return (int) sum;
    }

    public static void main(String[] args) {
        System.out.println(safeAdd(2_000_000_000, 2_000_000_000));
    }
}
