public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("converts to milliseconds", () -> {
            Harness.expectNear("elapsedMs(0, 1_500_000)", 1.5, Main.elapsedMs(0, 1_500_000), 1e-9);
            Harness.expectNear("elapsedMs(2_000_000, 2_250_000)", 0.25, Main.elapsedMs(2_000_000, 2_250_000), 1e-9);
        });
        Harness.finish();
    }
}
