import java.util.ArrayDeque;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class Pool<T> {
    private final Supplier<T> factory;
    private final Consumer<T> reset;
    private final int maxKept;
    private final ArrayDeque<T> idle = new ArrayDeque<>();
    private int created;

    Pool(Supplier<T> factory, Consumer<T> reset, int maxKept) {
        this.factory = factory;
        this.reset = reset;
        this.maxKept = maxKept;
    }

    T borrow() {
        T object = idle.poll();
        if (object != null) return object;
        created++;
        return factory.get();
    }

    void release(T object) {
        reset.accept(object);
        if (idle.size() < maxKept) idle.push(object);
    }

    int created() {
        return created;
    }

    int kept() {
        return idle.size();
    }
}
