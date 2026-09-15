import java.util.ArrayList;
import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("sum of any numbers", () -> {
            Harness.expectNear("sum(List<Integer> [1, 2, 3])", 6, Main.sum(List.of(1, 2, 3)), 1e-9);
            Harness.expectNear("sum(List<Double> [1.5, 2.25])", 3.75, Main.sum(List.of(1.5, 2.25)), 1e-9);
            List<Number> mixed = List.of(1, 2.5, 10L);
            Harness.expectNear("sum(List<Number> [1, 2.5, 10L])", 13.5, Main.sum(mixed), 1e-9);
        });
        Harness.check("copy into a wider list", () -> {
            List<Number> target = new ArrayList<>(List.of(0.5));
            List<Integer> source = List.of(7, 8);
            Harness.expect("copyInto(numbers, [7, 8])", 2, Main.copyInto(target, source));
            Harness.expect("target after copyInto", List.of(0.5, 7, 8), target);
        });
        Harness.check("fill a list", () -> {
            List<Object> target = new ArrayList<>();
            Main.fill(target, "x", 3);
            Harness.expect("fill(objects, \"x\", 3)", List.of("x", "x", "x"), target);
            List<Integer> none = new ArrayList<>();
            Main.fill(none, 5, 0);
            Harness.expect("fill(list, 5, 0)", List.of(), none);
        });
        Harness.finish();
    }
}
