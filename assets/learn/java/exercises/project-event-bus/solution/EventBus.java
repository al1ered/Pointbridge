import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

public class EventBus {
    private record Subscription(Class<?> type, int priority, long order, Consumer<Object> handler) {}

    private final List<Subscription> subscriptions = new ArrayList<>();
    private long nextOrder;

    @SuppressWarnings("unchecked")
    <E> Runnable subscribe(Class<E> type, int priority, Consumer<? super E> handler) {
        Subscription s = new Subscription(type, priority, nextOrder++, (Consumer<Object>) handler);
        subscriptions.add(s);
        return () -> subscriptions.remove(s);
    }

    <E> E post(E event) {
        List<Subscription> matching = new ArrayList<>();
        for (Subscription s : subscriptions) if (s.type().isInstance(event)) matching.add(s);
        matching.sort(Comparator.comparingInt(Subscription::priority).reversed().thenComparingLong(Subscription::order));
        for (Subscription s : matching) {
            if (event instanceof Cancellable c && c.isCancelled()) break;
            s.handler().accept(event);
        }
        return event;
    }
}
