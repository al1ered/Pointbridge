import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

public class Main {
    static List<Integer> computeAll(List<Callable<Integer>> tasks, int threads) {
        // TODO: this runs everything one by one on the calling thread
        List<Integer> results = new ArrayList<>();
        for (Callable<Integer> task : tasks) {
            try {
                results.add(task.call());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        return results;
    }
}
