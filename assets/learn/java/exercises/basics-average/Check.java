public class Check {
    public static void main(String[] args) {
        Harness.check("several values", () -> {
            Harness.expectNear("average(1, 2)", 1.5, Main.average(1, 2), 1e-9);
            Harness.expectNear("average(10, 20, 30, 41)", 25.25, Main.average(10, 20, 30, 41), 1e-9);
            Harness.expectNear("average(-4, 4, 3)", 1.0, Main.average(-4, 4, 3), 1e-9);
        });
        Harness.check("one value", () -> Harness.expectNear("average(7)", 7.0, Main.average(7), 1e-9));
        Harness.check("no values", () -> Harness.expectNear("average()", 0.0, Main.average(), 1e-9));
        Harness.finish();
    }
}
