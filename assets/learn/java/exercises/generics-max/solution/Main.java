import java.util.List;

public class Main {
    static <T extends Comparable<? super T>> T max(List<T> items) {
        if (items.isEmpty()) throw new IllegalArgumentException("no items");
        T best = items.get(0);
        for (T item : items) {
            if (item.compareTo(best) > 0) best = item;
        }
        return best;
    }

    static <T extends Comparable<? super T>> boolean isSorted(List<T> items) {
        for (int i = 0; i + 1 < items.size(); i++) {
            if (items.get(i).compareTo(items.get(i + 1)) > 0) return false;
        }
        return true;
    }
}
