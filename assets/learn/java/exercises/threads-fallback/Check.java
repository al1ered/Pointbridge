import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public class Check {
    public static void main(String[] args) {
        Harness.check("fast value", () -> {
            CompletableFuture<String> fast = CompletableFuture.supplyAsync(() -> "steve");
            Harness.expect("withFallback(fast, 2000, \"default\")", "steve", Main.withFallback(fast, 2000, "default").get(3, TimeUnit.SECONDS));
        });
        Harness.check("timeout", () -> {
            CompletableFuture<String> slow = new CompletableFuture<>();
            long start = System.nanoTime();
            String value = Main.withFallback(slow, 150, "default").get(3, TimeUnit.SECONDS);
            Harness.expect("withFallback(never completes, 150, \"default\")", "default", value);
            Harness.expectTrue("the fallback should arrive after about 150 ms", (System.nanoTime() - start) / 1_000_000 < 2500);
        });
        Harness.check("failure", () -> {
            CompletableFuture<String> failed = CompletableFuture.failedFuture(new IllegalStateException("offline"));
            Harness.expect("withFallback(failed, 2000, \"default\")", "default", Main.withFallback(failed, 2000, "default").get(3, TimeUnit.SECONDS));
        });
        Harness.finish();
    }
}
