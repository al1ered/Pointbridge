import java.util.ArrayDeque;

public class FrameTimer {
    private final int warmupFrames, window;
    private int skipped;
    private final ArrayDeque<Long> frames = new ArrayDeque<>();

    FrameTimer(int warmupFrames, int window) {
        this.warmupFrames = warmupFrames;
        this.window = window;
    }

    void record(long frameNanos) {
        if (skipped < warmupFrames) { skipped++; return; }
        frames.addLast(frameNanos);
        while (frames.size() > window) frames.removeFirst();
    }

    double averageMs() {
        return frames.stream().mapToLong(Long::longValue).average().orElse(0) / 1e6;
    }

    double worstMs() {
        return frames.stream().mapToLong(Long::longValue).max().orElse(0) / 1e6;
    }

    int counted() {
        return frames.size();
    }
}
