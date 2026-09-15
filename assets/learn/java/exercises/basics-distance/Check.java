public class Check {
    public static void main(String[] args) {
        Harness.check("distance on the ground", () -> {
            Harness.expectNear("distance(0, 0, 3, 4)", 5.0, Main.distance(0, 0, 3, 4), 1e-9);
            Harness.expectNear("distance(-1, -1, 2, 3)", 5.0, Main.distance(-1, -1, 2, 3), 1e-9);
        });
        Harness.check("distance in 3D", () -> {
            Harness.expectNear("distance(0, 0, 0, 1, 2, 2)", 3.0, Main.distance(0, 0, 0, 1, 2, 2), 1e-9);
            Harness.expectNear("distance(1, 64, 1, 1, 70, 9)", 10.0, Main.distance(1, 64, 1, 1, 70, 9), 1e-9);
        });
        Harness.check("same point", () -> {
            Harness.expectNear("distance(5, 5, 5, 5)", 0.0, Main.distance(5, 5, 5, 5), 1e-9);
            Harness.expectNear("distance(1, 2, 3, 1, 2, 3)", 0.0, Main.distance(1, 2, 3, 1, 2, 3), 1e-9);
        });
        Harness.finish();
    }
}
