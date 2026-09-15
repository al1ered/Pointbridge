public class Cooldown {
    private final int length;
    private long now, readyAt;

    Cooldown(int ticks) {
        length = ticks;
    }

    boolean ready() {
        return now >= readyAt;
    }

    void trigger() {
        readyAt = now + length;
    }

    void tick() {
        now++;
    }
}
