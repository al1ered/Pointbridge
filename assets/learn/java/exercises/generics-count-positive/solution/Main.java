import java.util.Collection;

public class Main {
    static int countPositive(Collection<? extends Number> numbers) {
        int count = 0;
        for (Number n : numbers) {
            if (n.doubleValue() > 0) count++;
        }
        return count;
    }
}
