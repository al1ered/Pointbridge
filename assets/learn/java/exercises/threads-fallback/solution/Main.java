import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public class Main {
    static CompletableFuture<String> withFallback(CompletableFuture<String> source, long timeoutMs, String fallback) {
        return source.completeOnTimeout(fallback, timeoutMs, TimeUnit.MILLISECONDS).exceptionally(error -> fallback);
    }
}
