public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("integers", () -> {
            Harness.expect("countPositive(List.of(3, -1, 0, 5))", 2, Main.countPositive(java.util.List.of(3, -1, 0, 5)));
        });
        Harness.check("doubles", () -> {
            Harness.expect("countPositive(List.of(0.5, -2.5, 1.0))", 2, Main.countPositive(java.util.List.of(0.5, -2.5, 1.0)));
        });
        Harness.finish();
    }
}
