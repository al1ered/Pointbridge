import java.util.function.Supplier;

public class Main {
    static <T> T retry(int attempts, Supplier<T> action) {
        // TODO
        return action.get();
    }
}
