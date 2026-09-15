import java.util.ArrayList;
import java.util.List;

public class MainThreadQueue {
    private final List<Runnable> tasks = new ArrayList<>();

    void execute(Runnable task) {
        tasks.add(task);
    }

    boolean isMainThread() {
        return true;
    }

    int runPending() {
        int ran = 0;
        while (!tasks.isEmpty()) {
            tasks.remove(0).run();
            ran++;
        }
        return ran;
    }
}
