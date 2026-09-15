public class Check {
    public static void main(String[] args) {
        Harness.check("ticks to seconds", () -> {
            Harness.expectNear("ticksToSeconds(20)", 1.0, Main.ticksToSeconds(20), 1e-9);
            Harness.expectNear("ticksToSeconds(30)", 1.5, Main.ticksToSeconds(30), 1e-9);
            Harness.expectNear("ticksToSeconds(0)", 0.0, Main.ticksToSeconds(0), 1e-9);
        });
        Harness.check("fractions are kept", () -> {
            double five = Main.ticksToSeconds(5);
            if (five == 0.0)
                Harness.fail("5 ticks gave 0.0 seconds: dividing two ints drops the fraction. Divide by 20.0 instead of 20 (see Converting between numbers).");
            Harness.expectNear("ticksToSeconds(5)", 0.25, five, 1e-9);
            Harness.expectNear("ticksToSeconds(1)", 0.05, Main.ticksToSeconds(1), 1e-9);
        });
        Harness.check("seconds to ticks", () -> {
            Harness.expect("secondsToTicks(1.5)", 30, Main.secondsToTicks(1.5));
            int small = Main.secondsToTicks(0.08);
            if (small == 1)
                Harness.fail("0.08 seconds gave 1 tick, but 0.08 × 20 is 1.6, which rounds to 2. A plain (int) cast chops the fraction off; round first with Math.round.");
            Harness.expect("secondsToTicks(0.08)", 2, small);
            Harness.expect("secondsToTicks(0.07)", 1, Main.secondsToTicks(0.07));
            Harness.expect("secondsToTicks(3)", 60, Main.secondsToTicks(3));
        });
        Harness.finish();
    }
}
