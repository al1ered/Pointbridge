import java.util.concurrent.atomic.AtomicLong;

public class SafeCounter {
    private final AtomicLong count = new AtomicLong();

    void increment() {
        count.incrementAndGet();
    }

    void add(int amount) {
        count.addAndGet(amount);
    }

    long get() {
        return count.get();
    }
}
