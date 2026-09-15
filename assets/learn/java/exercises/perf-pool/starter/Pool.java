import java.util.function.Consumer;
import java.util.function.Supplier;

public class Pool<T> {
    private final Supplier<T> factory;

    Pool(Supplier<T> factory, Consumer<T> reset, int maxKept) {
        this.factory = factory;
    }

    T borrow() {
        // TODO: always creates
        return factory.get();
    }

    void release(T object) {
        // TODO
    }

    int created() {
        return 0;
    }

    int kept() {
        return 0;
    }
}
