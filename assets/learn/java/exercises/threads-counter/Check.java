import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

public class Check {
    public static void main(String[] args) {
        Harness.check("counts on one thread", () -> {
            SafeCounter c = new SafeCounter();
            c.increment();
            c.add(41);
            Harness.expect("get() after increment and add(41)", 42L, c.get());
        });
        Harness.check("exact under contention", () -> {
            SafeCounter c = new SafeCounter();
            CountDownLatch start = new CountDownLatch(1);
            List<Thread> threads = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                Thread thread = new Thread(() -> {
                    try { start.await(); } catch (InterruptedException e) { return; }
                    for (int i = 0; i < 50_000; i++) {
                        c.increment();
                        c.add(2);
                    }
                });
                threads.add(thread);
                thread.start();
            }
            start.countDown();
            for (Thread thread : threads) thread.join();
            Harness.expect("get() after 8 threads x 50,000 x (increment + add(2))", 1_200_000L, c.get());
        });
        Harness.finish();
    }
}
