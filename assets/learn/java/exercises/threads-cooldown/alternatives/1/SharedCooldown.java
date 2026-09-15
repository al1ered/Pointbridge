public class SharedCooldown {
    private final long cooldownMs;
    private long lastUse;
    private boolean used;

    SharedCooldown(long cooldownMs) {
        this.cooldownMs = cooldownMs;
    }

    synchronized boolean tryUse(long nowMs) {
        if (used && nowMs - lastUse < cooldownMs) return false;
        used = true;
        lastUse = nowMs;
        return true;
    }
}
