public class FpsWindow {
    private final double[] ring;
    private int next, count;

    FpsWindow(int size) {
        ring = new double[Math.max(1, size)];
    }

    void add(double fps) {
        ring[next] = fps;
        next = (next + 1) % ring.length;
        count = Math.min(count + 1, ring.length);
    }

    double average() {
        if (count == 0) return 0;
        double sum = 0;
        for (int i = 0; i < count; i++) sum += ring[i];
        return sum / count;
    }

    double min() {
        if (count == 0) return 0;
        double min = ring[0];
        for (int i = 1; i < count; i++) min = Math.min(min, ring[i]);
        return min;
    }
}
