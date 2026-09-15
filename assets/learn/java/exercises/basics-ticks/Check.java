public class Check {
    public static void main(String[] args) {
        Harness.check("ticks to seconds", () -> {
            Harness.expectNear("ticksToSeconds(20)", 1.0, Main.ticksToSeconds(20), 1e-9);
            Harness.expectNear("ticksToSeconds(30)", 1.5, Main.ticksToSeconds(30), 1e-9);
            Harness.expectNear("ticksToSeconds(0)", 0.0, Main.ticksToSeconds(0), 1e-9);
        });
        Harness.check("fractions are kept", () -> {
            Harness.expectNear("ticksToSeconds(5)", 0.25, Main.ticksToSeconds(5), 1e-9);
            Harness.expectNear("ticksToSeconds(1)", 0.05, Main.ticksToSeconds(1), 1e-9);
        });
        Harness.check("seconds to ticks", () -> {
            Harness.expect("secondsToTicks(1.5)", 30, Main.secondsToTicks(1.5));
            Harness.expect("secondsToTicks(0.08)", 2, Main.secondsToTicks(0.08));
            Harness.expect("secondsToTicks(0.07)", 1, Main.secondsToTicks(0.07));
            Harness.expect("secondsToTicks(3)", 60, Main.secondsToTicks(3));
        });
        Harness.finish();
    }
}
