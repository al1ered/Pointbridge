import java.util.Collection;
import java.util.List;

public class Main {
    static double sum(Collection<? extends Number> numbers) {
        double total = 0;
        for (Number n : numbers) total += n.doubleValue();
        return total;
    }

    static <T> int copyInto(List<? super T> target, List<? extends T> source) {
        for (T item : source) target.add(item);
        return source.size();
    }

    static <T> void fill(List<? super T> target, T value, int times) {
        for (int i = 0; i < times; i++) target.add(value);
    }
}
