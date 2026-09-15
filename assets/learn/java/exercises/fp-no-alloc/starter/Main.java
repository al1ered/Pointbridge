import java.util.stream.IntStream;

public class Main {
    static int nearestIndex(double[] xs, double[] zs, double px, double pz) {
        // TODO: this version is correct but allocates on every call
        return IntStream.range(0, xs.length)
                .boxed()
                .min((a, b) -> Double.compare(dist(xs[a], zs[a], px, pz), dist(xs[b], zs[b], px, pz)))
                .orElse(-1);
    }

    static double dist(double x, double z, double px, double pz) {
        return Math.hypot(x - px, z - pz);
    }
}
