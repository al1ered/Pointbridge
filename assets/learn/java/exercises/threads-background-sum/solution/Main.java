import java.util.concurrent.atomic.AtomicLong;

public class Main {
    static long sumInBackground(int[] values) throws InterruptedException {
        AtomicLong total = new AtomicLong();
        Thread worker = new Thread(() -> {
            for (int v : values) total.addAndGet(v);
        });
        worker.start();
        worker.join();
        return total.get();
    }
}
