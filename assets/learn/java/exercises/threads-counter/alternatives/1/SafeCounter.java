public class SafeCounter {
    private long count;

    synchronized void increment() {
        count++;
    }

    synchronized void add(int amount) {
        count += amount;
    }

    synchronized long get() {
        return count;
    }
}
