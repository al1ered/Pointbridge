import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public class Main {
    static <T> T retry(int attempts, Supplier<T> action) {
        if (attempts < 1) throw new IllegalArgumentException("attempts must be at least 1: " + attempts);
        List<RuntimeException> failures = new ArrayList<>();
        for (int i = 0; i < attempts; i++) {
            try {
                return action.get();
            } catch (RuntimeException e) {
                failures.add(e);
            }
        }
        RuntimeException last = failures.remove(failures.size() - 1);
        for (RuntimeException earlier : failures) last.addSuppressed(earlier);
        throw last;
    }
}
