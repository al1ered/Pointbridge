public class Check {
    public static void main(String[] args) {
        Harness.check("ignores warm-up", () -> {
            FrameTimer t = new FrameTimer(3, 10);
            t.record(900_000_000L);
            t.record(800_000_000L);
            t.record(700_000_000L);
            Harness.expect("counted() after only warm-up frames", 0, t.counted());
            t.record(16_000_000L);
            Harness.expect("counted() after one real frame", 1, t.counted());
            Harness.expectNear("worstMs()", 16, t.worstMs(), 1e-9);
        });
        Harness.check("average and worst", () -> {
            FrameTimer t = new FrameTimer(0, 10);
            t.record(10_000_000L);
            t.record(20_000_000L);
            t.record(33_300_000L);
            Harness.expectNear("averageMs() of 10, 20 and 33.3 ms", 21.1, t.averageMs(), 1e-9);
            Harness.expectNear("worstMs()", 33.3, t.worstMs(), 1e-9);
        });
        Harness.check("sliding window", () -> {
            FrameTimer t = new FrameTimer(1, 3);
            for (long ms : new long[]{500, 100, 10, 20, 30, 40}) t.record(ms * 1_000_000L);
            Harness.expect("counted()", 3, t.counted());
            Harness.expectNear("averageMs() of the last 3", 30, t.averageMs(), 1e-9);
            Harness.expectNear("worstMs() of the last 3", 40, t.worstMs(), 1e-9);
        });
        Harness.check("empty", () -> {
            FrameTimer t = new FrameTimer(5, 5);
            Harness.expectNear("averageMs() with nothing counted", 0, t.averageMs(), 1e-9);
            Harness.expectNear("worstMs() with nothing counted", 0, t.worstMs(), 1e-9);
        });
        Harness.finish();
    }
}
