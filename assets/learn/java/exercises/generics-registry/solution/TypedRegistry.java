import java.util.HashMap;
import java.util.Map;

public class TypedRegistry {
    private final Map<Class<?>, Object> values = new HashMap<>();

    <T> void put(Class<T> type, T value) {
        values.put(type, value);
    }

    <T> T get(Class<T> type) {
        return type.cast(values.get(type));
    }

    <T> T getOrDefault(Class<T> type, T fallback) {
        T value = get(type);
        return value == null ? fallback : value;
    }

    boolean has(Class<?> type) {
        return values.containsKey(type);
    }
}
