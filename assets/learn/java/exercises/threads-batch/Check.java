import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

public class Check {
    public static void main(String[] args) {
        Harness.check("results in order", () -> {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                int n = i;
                tasks.add(() -> { Thread.sleep((10 - n) * 5L); return n * n; });
            }
            Harness.expect("computeAll(squares of 0..9, 4 threads)", List.of(0, 1, 4, 9, 16, 25, 36, 49, 64, 81), Main.computeAll(tasks, 4));
        });
        Harness.check("runs in parallel", () -> {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) tasks.add(() -> { Thread.sleep(400); return 1; });
            long start = System.nanoTime();
            Main.computeAll(tasks, 8);
            long ms = (System.nanoTime() - start) / 1_000_000;
            Harness.expectTrue("8 tasks of 400 ms on 8 threads took " + ms + " ms; in parallel they finish in well under 3200 ms", ms < 2000);
        });
        Harness.check("task failure", () -> {
            List<Callable<Integer>> tasks = List.of(() -> 1, () -> { throw new ArithmeticException("bad maths"); }, () -> 3);
            try {
                Main.computeAll(tasks, 2);
                Harness.fail("computeAll with a failing task should throw IllegalStateException");
            } catch (IllegalStateException e) {
                Harness.expectTrue("the cause should be the task's ArithmeticException, it was " + e.getCause(), e.getCause() instanceof ArithmeticException);
            }
        });
        Harness.finish();
    }
}
