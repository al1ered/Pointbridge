import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

public class Main {
    static Function<Double, Double> pipeline(List<Function<Double, Double>> steps) {
        Function<Double, Double> result = Function.identity();
        for (Function<Double, Double> step : steps) result = result.andThen(step);
        return result;
    }

    static Supplier<Integer> counter(int start) {
        AtomicInteger next = new AtomicInteger(start);
        return next::getAndIncrement;
    }
}
