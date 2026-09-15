import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class Check {
    public static void main(String[] args) {
        Harness.check("runs in order", () -> {
            MainThreadQueue q = new MainThreadQueue();
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                int n = i;
                q.execute(() -> order.add(n));
            }
            Harness.expect("runPending()", 5, q.runPending());
            Harness.expect("the order tasks ran in", List.of(0, 1, 2, 3, 4), order);
            Harness.expect("runPending() with nothing queued", 0, q.runPending());
        });
        Harness.check("tasks from other threads", () -> {
            MainThreadQueue q = new MainThreadQueue();
            AtomicInteger ran = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            List<Thread> threads = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                Thread thread = new Thread(() -> {
                    try { start.await(); } catch (InterruptedException e) { return; }
                    for (int i = 0; i < 5_000; i++) q.execute(ran::incrementAndGet);
                });
                threads.add(thread);
                thread.start();
            }
            start.countDown();
            int total = 0;
            boolean alive = true;
            while (alive) {
                alive = false;
                for (Thread thread : threads) alive |= thread.isAlive();
                total += q.runPending();
            }
            for (Thread thread : threads) thread.join();
            total += q.runPending();
            Harness.expect("tasks run after 8 threads queued 5,000 each", 40_000, ran.get());
            Harness.expect("sum of runPending() results", 40_000, total);
        });
        Harness.check("new tasks wait", () -> {
            MainThreadQueue q = new MainThreadQueue();
            AtomicInteger runs = new AtomicInteger();
            Runnable[] again = new Runnable[1];
            again[0] = () -> { runs.incrementAndGet(); q.execute(again[0]); };
            q.execute(again[0]);
            Harness.expect("runPending() with a task that re-queues itself", 1, q.runPending());
            Harness.expect("runPending() the next time", 1, q.runPending());
            Harness.expect("times the task ran", 2, runs.get());
        });
        Harness.check("failures don't stop the queue", () -> {
            MainThreadQueue q = new MainThreadQueue();
            AtomicBoolean last = new AtomicBoolean();
            q.execute(() -> {});
            q.execute(() -> { throw new IllegalStateException("broken task"); });
            q.execute(() -> last.set(true));
            Harness.expect("runPending() with a throwing task in the middle", 3, q.runPending());
            Harness.expect("the task after the failing one ran", true, last.get());
        });
        Harness.check("main thread check", () -> {
            MainThreadQueue q = new MainThreadQueue();
            Harness.expect("isMainThread() on the creating thread", true, q.isMainThread());
            AtomicBoolean other = new AtomicBoolean(true);
            Thread t = new Thread(() -> other.set(q.isMainThread()));
            t.start();
            t.join();
            Harness.expect("isMainThread() on another thread", false, other.get());
        });
        Harness.finish();
    }
}
