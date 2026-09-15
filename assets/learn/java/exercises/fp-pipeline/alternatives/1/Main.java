import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

public class Main {
    static Function<Double, Double> pipeline(List<Function<Double, Double>> steps) {
        return x -> {
            double value = x;
            for (Function<Double, Double> step : steps) value = step.apply(value);
            return value;
        };
    }

    static Supplier<Integer> counter(int start) {
        int[] next = {start};
        return () -> next[0]++;
    }
}
