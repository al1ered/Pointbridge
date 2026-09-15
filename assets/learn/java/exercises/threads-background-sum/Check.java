public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("sums on a thread", () -> {
            Harness.expect("sumInBackground({1, 2, 3})", 6L, Main.sumInBackground(new int[]{1, 2, 3}));
            Harness.expect("sumInBackground({2_000_000_000, 2_000_000_000})", 4_000_000_000L, Main.sumInBackground(new int[]{2_000_000_000, 2_000_000_000}));
        });
        Harness.finish();
    }
}
