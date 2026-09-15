import java.util.function.LongSupplier;

public class Stopwatch {
    private final LongSupplier clock;
    private long startNanos, lastNanos;
    private boolean running;

    Stopwatch(LongSupplier clockNanos) {
        this.clock = clockNanos;
    }

    void start() {
        startNanos = clock.getAsLong();
        running = true;
    }

    long stop() {
        if (!running) throw new IllegalStateException("stopwatch isn't running");
        lastNanos = clock.getAsLong() - startNanos;
        running = false;
        return lastNanos;
    }

    double lastMillis() {
        return lastNanos / 1_000_000.0;
    }

    boolean running() {
        return running;
    }
}
