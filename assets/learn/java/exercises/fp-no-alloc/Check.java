public class Check {
    public static void main(String[] args) {
        double[] xs = {10, -3, 4, 4}, zs = {10, 1, 2, 2};
        Harness.check("finds the nearest", () -> {
            Harness.expect("nearestIndex(points, 5, 3)", 2, Main.nearestIndex(xs, zs, 5, 3));
            Harness.expect("nearestIndex(points, -2, 0)", 1, Main.nearestIndex(xs, zs, -2, 0));
            Harness.expect("nearestIndex(points, 9, 9)", 0, Main.nearestIndex(xs, zs, 9, 9));
        });
        Harness.check("ties and empty", () -> {
            Harness.expect("nearestIndex with points 2 and 3 equally near", 2, Main.nearestIndex(xs, zs, 4, 2));
            Harness.expect("nearestIndex(no points)", -1, Main.nearestIndex(new double[0], new double[0], 0, 0));
        });
        Harness.check("no allocation", () -> {
            double[] bx = new double[64], bz = new double[64];
            for (int i = 0; i < 64; i++) { bx[i] = Math.sin(i) * 100; bz[i] = Math.cos(i) * 100; }
            int[] sink = {0};
            for (int i = 0; i < 50_000; i++) sink[0] += Main.nearestIndex(bx, bz, i % 50, 7);
            long bytes = Harness.allocated(() -> {
                for (int i = 0; i < 200_000; i++) sink[0] += Main.nearestIndex(bx, bz, i % 50, 7);
            });
            Harness.expectTrue("200,000 calls allocated " + bytes + " bytes; a plain loop allocates nothing", bytes >= 0 && bytes < 100_000);
        });
        Harness.finish();
    }
}
