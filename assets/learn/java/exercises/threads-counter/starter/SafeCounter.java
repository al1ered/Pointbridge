public class SafeCounter {
    private long count;

    void increment() {
        count++;
    }

    void add(int amount) {
        count += amount;
    }

    long get() {
        return count;
    }
}
