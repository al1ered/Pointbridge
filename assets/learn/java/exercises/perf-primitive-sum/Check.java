public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("adds everything", () -> {
            Harness.expect("total({1, 2, 3})", 6L, Main.total(new int[]{1, 2, 3}));
            Harness.expect("total({2_000_000_000, 2_000_000_000})", 4_000_000_000L, Main.total(new int[]{2_000_000_000, 2_000_000_000}));
        });
        Harness.finish();
    }
}
