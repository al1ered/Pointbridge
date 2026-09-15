import java.util.List;
import java.util.function.Supplier;

public class Check {
    static Supplier<String> failingTimes(int failures, List<RuntimeException> made) {
        int[] calls = {0};
        return () -> {
            calls[0]++;
            if (calls[0] <= failures) {
                RuntimeException e = new IllegalStateException("fail " + calls[0]);
                made.add(e);
                throw e;
            }
            return "ok after " + (calls[0] - 1);
        };
    }

    public static void main(String[] args) {
        Harness.check("first success", () -> Harness.expect("retry(3, succeeds at once)", "ok after 0", Main.retry(3, failingTimes(0, new java.util.ArrayList<>()))));
        Harness.check("retries failures", () -> Harness.expect("retry(3, fails twice)", "ok after 2", Main.retry(3, failingTimes(2, new java.util.ArrayList<>()))));
        Harness.check("last error with suppressed", () -> {
            List<RuntimeException> made = new java.util.ArrayList<>();
            try {
                Main.retry(3, failingTimes(10, made));
                Harness.fail("retry(3, always fails) should throw");
            } catch (IllegalStateException e) {
                Harness.expect("the thrown exception's message", "fail 3", e.getMessage());
                Harness.expect("the number of suppressed exceptions", 2, e.getSuppressed().length);
                Harness.expect("the first suppressed message", "fail 1", e.getSuppressed()[0].getMessage());
                Harness.expect("the second suppressed message", "fail 2", e.getSuppressed()[1].getMessage());
            }
        });
        Harness.check("bad attempts", () -> {
            int[] calls = {0};
            Harness.expectThrows("retry(0, action)", IllegalArgumentException.class, () -> Main.retry(0, () -> { calls[0]++; return "x"; }));
            Harness.expect("action calls for retry(0, ...)", 0, calls[0]);
        });
        Harness.finish();
    }
}
