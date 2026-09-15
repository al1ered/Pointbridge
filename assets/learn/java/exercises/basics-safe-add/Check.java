public class Check {
    public static void main(String[] args) {
        Harness.check("normal sums", () -> {
            Harness.expect("safeAdd(2, 3)", 5, Main.safeAdd(2, 3));
            Harness.expect("safeAdd(-7, 4)", -3, Main.safeAdd(-7, 4));
            Harness.expect("safeAdd(0, 0)", 0, Main.safeAdd(0, 0));
        });
        Harness.check("clamps at the top", () -> {
            Harness.expect("safeAdd(2_000_000_000, 2_000_000_000)", Integer.MAX_VALUE, Main.safeAdd(2_000_000_000, 2_000_000_000));
            Harness.expect("safeAdd(Integer.MAX_VALUE, 1)", Integer.MAX_VALUE, Main.safeAdd(Integer.MAX_VALUE, 1));
        });
        Harness.check("clamps at the bottom", () -> {
            Harness.expect("safeAdd(Integer.MIN_VALUE, -1)", Integer.MIN_VALUE, Main.safeAdd(Integer.MIN_VALUE, -1));
            Harness.expect("safeAdd(-2_000_000_000, -2_000_000_000)", Integer.MIN_VALUE, Main.safeAdd(-2_000_000_000, -2_000_000_000));
        });
        Harness.finish();
    }
}
