public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("moves every particle", () -> {
            double[] x = {0, 10, -2};
            Main.move(x, new double[]{2, -4, 0}, 0.5);
            Harness.expectNear("x[0] after moving", 1.0, x[0], 1e-9);
            Harness.expectNear("x[1] after moving", 8.0, x[1], 1e-9);
            Harness.expectNear("x[2] after moving", -2.0, x[2], 1e-9);
        });
        Harness.finish();
    }
}
