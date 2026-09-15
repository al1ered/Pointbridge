import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class Main {
    static int squareInPool(int x) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            return pool.submit(() -> x * x).get();
        } finally {
            pool.shutdown();
        }
    }
}
