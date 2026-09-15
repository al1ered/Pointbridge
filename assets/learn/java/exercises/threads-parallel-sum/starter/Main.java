public class Main {
    static long parallelSum(int[] values, int threads) {
        // TODO: split the work across threads
        long sum = 0;
        for (int v : values) sum += v;
        return sum;
    }
}
