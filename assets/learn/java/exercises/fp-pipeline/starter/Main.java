import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

public class Main {
    static Function<Double, Double> pipeline(List<Function<Double, Double>> steps) {
        // TODO
        return x -> 0.0;
    }

    static Supplier<Integer> counter(int start) {
        // TODO
        return () -> start;
    }
}
