public class ItemStack {
    static final int MAX = 64;
    private final String item;
    private int count;

    ItemStack(String item, int count) {
        if (count < 1 || count > MAX) throw new IllegalArgumentException("count must be 1.." + MAX + ": " + count);
        this.item = item;
        this.count = count;
    }

    String item() {
        return item;
    }

    int count() {
        return count;
    }

    int add(int amount) {
        if (amount < 0) throw new IllegalArgumentException("amount can't be negative: " + amount);
        int added = Math.min(MAX - count, amount);
        count += added;
        return amount - added;
    }

    boolean take(int amount) {
        if (amount > count) return false;
        count -= amount;
        return true;
    }
}
