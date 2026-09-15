import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

public class Keybinds {
    private final EnumMap<Action, Integer> binds = new EnumMap<>(Action.class);

    void bind(Action action, int key) {
        binds.values().removeIf(k -> k == key);
        binds.put(action, key);
    }

    int keyFor(Action action) {
        return binds.getOrDefault(action, -1);
    }

    Action actionFor(int key) {
        for (Map.Entry<Action, Integer> e : binds.entrySet()) {
            if (e.getValue() == key) return e.getKey();
        }
        return null;
    }

    void unbind(Action action) {
        binds.remove(action);
    }

    Map<Action, Integer> all() {
        return Collections.unmodifiableMap(binds);
    }
}
