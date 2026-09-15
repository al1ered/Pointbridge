public class Main {
    static int nearestIndex(double[] xs, double[] zs, double px, double pz) {
        int best = -1;
        double bestDistance = Double.MAX_VALUE;
        for (int i = 0; i < xs.length; i++) {
            double dx = xs[i] - px, dz = zs[i] - pz;
            double d = dx * dx + dz * dz;
            if (d < bestDistance) {
                bestDistance = d;
                best = i;
            }
        }
        return best;
    }
}
