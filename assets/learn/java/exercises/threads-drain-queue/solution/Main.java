import java.util.Queue;

public class Main {
    static void runQueued(Queue<Runnable> tasks) {
        Runnable task;
        while ((task = tasks.poll()) != null) task.run();
    }
}
