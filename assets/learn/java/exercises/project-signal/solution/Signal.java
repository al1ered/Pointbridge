import java.util.ArrayList;
import java.util.List;

public class Signal {
    private final List<Runnable> listeners = new ArrayList<>();

    void subscribe(Runnable listener) {
        listeners.add(listener);
    }

    void fire() {
        for (Runnable listener : listeners) listener.run();
    }
}
