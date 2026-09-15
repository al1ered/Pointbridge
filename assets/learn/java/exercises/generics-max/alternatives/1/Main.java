import java.util.Collections;
import java.util.List;

public class Main {
    static <T extends Comparable<? super T>> T max(List<T> items) {
        if (items.isEmpty()) throw new IllegalArgumentException("empty");
        return Collections.max(items);
    }

    static <T extends Comparable<? super T>> boolean isSorted(List<T> items) {
        return java.util.stream.IntStream.range(1, items.size()).allMatch(i -> items.get(i - 1).compareTo(items.get(i)) <= 0);
    }
}
