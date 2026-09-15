public class FrameTimer {
    private final int warmup;
    private final long[] ring;
    private long seen;
    private int next, count;

    FrameTimer(int warmupFrames, int window) {
        warmup = Math.max(0, warmupFrames);
        ring = new long[Math.max(1, window)];
    }

    void record(long frameNanos) {
        if (seen++ < warmup) return;
        ring[next] = frameNanos;
        next = (next + 1) % ring.length;
        count = Math.min(count + 1, ring.length);
    }

    double averageMs() {
        if (count == 0) return 0;
        long total = 0;
        for (int i = 0; i < count; i++) total += ring[i];
        return total / (double) count / 1_000_000.0;
    }

    double worstMs() {
        long worst = 0;
        for (int i = 0; i < count; i++) worst = Math.max(worst, ring[i]);
        return worst / 1_000_000.0;
    }

    int counted() {
        return count;
    }
}
