import java.util.ArrayList;
import java.util.List;

public class Main {
    static long parallelSum(int[] values, int threads) {
        if (threads < 1) throw new IllegalArgumentException("threads must be at least 1: " + threads);
        long[] results = new long[threads];
        int size = Math.max(1, (values.length + threads - 1) / threads);
        List<Thread> workers = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int index = t, from = Math.min(values.length, t * size), to = Math.min(values.length, from + size);
            Thread worker = new Thread(() -> {
                long sum = 0;
                for (int i = from; i < to; i++) sum += values[i];
                results[index] = sum;
            });
            workers.add(worker);
            worker.start();
        }
        for (Thread worker : workers) {
            try {
                worker.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted", e);
            }
        }
        long total = 0;
        for (long r : results) total += r;
        return total;
    }
}
