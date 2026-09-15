public class Health {
    private final int max;
    private int current;

    Health(int max) {
        if (max < 1) throw new IllegalArgumentException("max must be at least 1: " + max);
        this.max = max;
        this.current = max;
    }

    int current() {
        return current;
    }

    int max() {
        return max;
    }

    void damage(int amount) {
        if (amount < 0) throw new IllegalArgumentException("damage can't be negative: " + amount);
        current = Math.max(0, current - amount);
    }

    void heal(int amount) {
        if (amount < 0) throw new IllegalArgumentException("healing can't be negative: " + amount);
        current = Math.min(max, current + amount);
    }

    boolean isDead() {
        return current == 0;
    }
}
