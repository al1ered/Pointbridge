import java.util.function.Supplier;

public class Injector {
    void inject(String method, At at, Callback callback) {
        // TODO
    }

    Object invoke(String method, Supplier<Object> original) {
        // TODO
        return original.get();
    }
}
