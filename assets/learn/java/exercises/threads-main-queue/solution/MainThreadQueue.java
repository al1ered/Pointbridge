import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

public class MainThreadQueue {
    private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    private final Thread main = Thread.currentThread();

    void execute(Runnable task) {
        tasks.add(task);
    }

    boolean isMainThread() {
        return Thread.currentThread() == main;
    }

    int runPending() {
        int pending = tasks.size(), ran = 0;
        for (int i = 0; i < pending; i++) {
            Runnable task = tasks.poll();
            if (task == null) break;
            try {
                task.run();
            } catch (RuntimeException e) {
                System.err.println("task failed: " + e);
            }
            ran++;
        }
        return ran;
    }
}
