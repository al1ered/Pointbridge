import java.util.List;

public class Main {
    static <T> T firstOfType(List<?> items, Class<T> type) {
        for (Object item : items) {
            if (type.isInstance(item)) return type.cast(item);
        }
        return null;
    }
}
