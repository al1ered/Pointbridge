import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public class Main {
    static List<Integer> computeAll(List<Callable<Integer>> tasks, int threads) {
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<Integer>> futures = pool.invokeAll(tasks);
            java.util.ArrayList<Integer> out = new java.util.ArrayList<>();
            for (Future<Integer> f : futures) out.add(f.get());
            return out;
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
