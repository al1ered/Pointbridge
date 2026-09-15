import java.util.concurrent.atomic.AtomicLong;

public class SharedCooldown {
    private final long cooldownMs;
    private final AtomicLong lastUse = new AtomicLong(Long.MIN_VALUE / 2);

    SharedCooldown(long cooldownMs) {
        this.cooldownMs = cooldownMs;
    }

    boolean tryUse(long nowMs) {
        while (true) {
            long last = lastUse.get();
            if (nowMs - last < cooldownMs) return false;
            if (lastUse.compareAndSet(last, nowMs)) return true;
        }
    }
}
