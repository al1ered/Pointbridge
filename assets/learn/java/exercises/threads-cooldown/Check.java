import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public class Check {
    public static void main(String[] args) {
        Harness.check("first use succeeds", () -> Harness.expect("tryUse(0) on a new cooldown", true, new SharedCooldown(500).tryUse(0)));
        Harness.check("waits for the cooldown", () -> {
            SharedCooldown c = new SharedCooldown(500);
            Harness.expect("tryUse(1000)", true, c.tryUse(1000));
            Harness.expect("tryUse(1499)", false, c.tryUse(1499));
            Harness.expect("tryUse(1500)", true, c.tryUse(1500));
            Harness.expect("tryUse(1600)", false, c.tryUse(1600));
        });
        Harness.check("exactly one winner", () -> {
            for (int round = 0; round < 40; round++) {
                SharedCooldown c = new SharedCooldown(1000);
                AtomicInteger wins = new AtomicInteger();
                CountDownLatch start = new CountDownLatch(1);
                List<Thread> threads = new ArrayList<>();
                for (int t = 0; t < 16; t++) {
                    Thread thread = new Thread(() -> {
                        try { start.await(); } catch (InterruptedException e) { return; }
                        if (c.tryUse(5000)) wins.incrementAndGet();
                    });
                    threads.add(thread);
                    thread.start();
                }
                start.countDown();
                for (Thread thread : threads) thread.join();
                Harness.expect("successful tryUse calls among 16 racing threads (round " + round + ")", 1, wins.get());
            }
        });
        Harness.finish();
    }
}
