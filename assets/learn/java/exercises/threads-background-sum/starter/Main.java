import java.util.concurrent.atomic.AtomicLong;

public class Main {
    static long sumInBackground(int[] values) throws InterruptedException {
        AtomicLong total = new AtomicLong();
        // TODO: start a thread that adds the values, then wait for it
        return total.get();
    }
}
