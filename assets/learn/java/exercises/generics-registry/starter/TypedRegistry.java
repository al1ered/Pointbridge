public class TypedRegistry {
    <T> void put(Class<T> type, T value) {
        // TODO
    }

    <T> T get(Class<T> type) {
        return null;
    }

    <T> T getOrDefault(Class<T> type, T fallback) {
        return null;
    }

    boolean has(Class<?> type) {
        return false;
    }
}
