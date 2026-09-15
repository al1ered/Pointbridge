import java.util.ArrayDeque;
import java.util.Deque;

public class FpsWindow {
    private final int size;
    private final Deque<Double> samples = new ArrayDeque<>();

    FpsWindow(int size) {
        this.size = Math.max(1, size);
    }

    void add(double fps) {
        samples.addLast(fps);
        if (samples.size() > size) samples.pollFirst();
    }

    double average() {
        if (samples.isEmpty()) return 0;
        double sum = 0;
        for (double s : samples) sum += s;
        return sum / samples.size();
    }

    double min() {
        if (samples.isEmpty()) return 0;
        double min = Double.MAX_VALUE;
        for (double s : samples) min = Math.min(min, s);
        return min;
    }
}
