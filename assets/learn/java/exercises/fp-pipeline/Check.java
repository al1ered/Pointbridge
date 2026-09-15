import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

public class Check {
    public static void main(String[] args) {
        Harness.check("steps run in order", () -> {
            Function<Double, Double> f = Main.pipeline(List.of(x -> x + 1, x -> x * 10, x -> x - 3));
            Harness.expectNear("pipeline(+1, *10, -3).apply(2.0)", 27, f.apply(2.0), 1e-9);
        });
        Harness.check("empty pipeline", () -> Harness.expectNear("pipeline([]).apply(4.5)", 4.5, Main.pipeline(List.of()).apply(4.5), 1e-9));
        Harness.check("counter counts up", () -> {
            Supplier<Integer> c = Main.counter(5);
            Harness.expect("first get()", 5, c.get());
            Harness.expect("second get()", 6, c.get());
            Harness.expect("third get()", 7, c.get());
        });
        Harness.check("counters are independent", () -> {
            Supplier<Integer> a = Main.counter(0), b = Main.counter(100);
            a.get();
            a.get();
            Harness.expect("b.get() after a counted twice", 100, b.get());
            Harness.expect("a.get()", 2, a.get());
        });
        Harness.finish();
    }
}
