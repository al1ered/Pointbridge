public class Check {
    public static void main(String[] args) {
        long[] now = {1_000_000_000L};
        Harness.check("measures with the clock", () -> {
            Stopwatch s = new Stopwatch(() -> now[0]);
            s.start();
            now[0] += 16_600_000L;
            Harness.expect("stop() after the clock moved 16,600,000 ns", 16_600_000L, s.stop());
        });
        Harness.check("milliseconds", () -> {
            Stopwatch s = new Stopwatch(() -> now[0]);
            Harness.expectNear("lastMillis() before any measurement", 0, s.lastMillis(), 1e-9);
            s.start();
            now[0] += 2_500_500L;
            s.stop();
            Harness.expectNear("lastMillis() after 2,500,500 ns", 2.5005, s.lastMillis(), 1e-9);
        });
        Harness.check("state", () -> {
            Stopwatch s = new Stopwatch(() -> now[0]);
            Harness.expect("running() before start", false, s.running());
            s.start();
            Harness.expect("running() after start", true, s.running());
            s.stop();
            Harness.expect("running() after stop", false, s.running());
        });
        Harness.check("stop without start", () -> {
            Stopwatch s = new Stopwatch(() -> now[0]);
            Harness.expectThrows("stop() on a new stopwatch", IllegalStateException.class, s::stop);
            s.start();
            s.stop();
            Harness.expectThrows("stop() twice", IllegalStateException.class, s::stop);
        });
        Harness.finish();
    }
}
