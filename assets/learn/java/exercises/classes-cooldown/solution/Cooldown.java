public class Cooldown {
    private final int ticks;
    private int remaining;

    Cooldown(int ticks) {
        this.ticks = ticks;
    }

    boolean ready() {
        return remaining == 0;
    }

    void trigger() {
        remaining = ticks;
    }

    void tick() {
        if (remaining > 0) remaining--;
    }
}
