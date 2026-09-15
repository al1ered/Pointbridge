import java.util.function.Consumer;

public class EventBus {
    <E> Runnable subscribe(Class<E> type, int priority, Consumer<? super E> handler) {
        // TODO
        return () -> {};
    }

    <E> E post(E event) {
        // TODO
        return event;
    }
}
