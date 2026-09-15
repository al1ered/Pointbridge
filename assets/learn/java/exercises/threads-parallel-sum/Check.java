public class Check {
    static long plain(int[] values) {
        long s = 0;
        for (int v : values) s += v;
        return s;
    }

    public static void main(String[] args) {
        Harness.check("same as a plain sum", () -> {
            int[] values = new int[100_003];
            for (int i = 0; i < values.length; i++) values[i] = (i * 7919) % 1000 - 500;
            Harness.expect("parallelSum(100,003 values, 4)", plain(values), Main.parallelSum(values, 4));
            Harness.expect("parallelSum(100,003 values, 1)", plain(values), Main.parallelSum(values, 1));
        });
        Harness.check("awkward splits", () -> {
            Harness.expect("parallelSum([1, 2, 3], 8)", 6L, Main.parallelSum(new int[]{1, 2, 3}, 8));
            Harness.expect("parallelSum([], 3)", 0L, Main.parallelSum(new int[0], 3));
            Harness.expect("parallelSum([MAX, MAX], 2)", 2L * Integer.MAX_VALUE, Main.parallelSum(new int[]{Integer.MAX_VALUE, Integer.MAX_VALUE}, 2));
        });
        Harness.check("uses threads", () -> {
            java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();
            long before = bean.getTotalStartedThreadCount();
            int[] values = new int[400_000];
            java.util.Arrays.fill(values, 1);
            Harness.expect("parallelSum(400,000 ones, 4)", 400_000L, Main.parallelSum(values, 4));
            long started = bean.getTotalStartedThreadCount() - before;
            Harness.expectTrue("parallelSum(values, 4) should start 4 threads, but it started " + started, started >= 4);
        });
        Harness.check("bad thread count", () -> Harness.expectThrows("parallelSum(values, 0)", IllegalArgumentException.class, () -> Main.parallelSum(new int[]{1}, 0)));
        Harness.finish();
    }
}
