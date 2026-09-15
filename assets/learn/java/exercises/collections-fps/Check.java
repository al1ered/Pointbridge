public class Check {
    public static void main(String[] args) {
        Harness.check("average of samples", () -> {
            FpsWindow w = new FpsWindow(5);
            w.add(60);
            w.add(30);
            Harness.expectNear("average() of 60 and 30", 45, w.average(), 1e-9);
        });
        Harness.check("drops the oldest", () -> {
            FpsWindow w = new FpsWindow(3);
            for (double fps : new double[]{10, 20, 30, 40, 50}) w.add(fps);
            Harness.expectNear("average() of the last 3 of 10..50", 40, w.average(), 1e-9);
            Harness.expectNear("min() of the last 3 of 10..50", 30, w.min(), 1e-9);
        });
        Harness.check("minimum", () -> {
            FpsWindow w = new FpsWindow(4);
            w.add(144);
            w.add(58.5);
            w.add(120);
            Harness.expectNear("min()", 58.5, w.min(), 1e-9);
        });
        Harness.check("empty window", () -> {
            FpsWindow w = new FpsWindow(10);
            Harness.expectNear("average() when empty", 0, w.average(), 1e-9);
            Harness.expectNear("min() when empty", 0, w.min(), 1e-9);
        });
        Harness.finish();
    }
}
