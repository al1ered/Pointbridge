public class SharedCooldown {
    private final long cooldownMs;
    private long lastUse = Long.MIN_VALUE / 2;

    SharedCooldown(long cooldownMs) {
        this.cooldownMs = cooldownMs;
    }

    boolean tryUse(long nowMs) {
        // TODO: this check-then-act races, and the boundary is off by one
        if (nowMs - lastUse <= cooldownMs) return false;
        Thread.yield();
        lastUse = nowMs;
        return true;
    }
}
