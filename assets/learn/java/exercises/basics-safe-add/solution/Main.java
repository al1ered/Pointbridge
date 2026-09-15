public class Main {
    static int safeAdd(int a, int b) {
        long sum = (long) a + b;
        return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, sum));
    }

    public static void main(String[] args) {
        System.out.println(safeAdd(2_000_000_000, 2_000_000_000));
    }
}
