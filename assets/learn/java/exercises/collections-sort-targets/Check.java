import java.util.ArrayList;
import java.util.List;

public class Check {
    public static void main(String[] args) {
        Target a = new Target("a", 3, 20), b = new Target("b", 1, 20), c = new Target("c", 3, 5), d = new Target("d", 3, 5), e = new Target("e", 0.5, 30);
        Harness.check("nearest first", () -> Harness.expect("sortTargets(b, e)", List.of(e, b), Main.sortTargets(List.of(b, e))));
        Harness.check("ties broken by health", () -> Harness.expect("sortTargets(a, c)", List.of(c, a), Main.sortTargets(List.of(a, c))));
        Harness.check("then by name", () -> Harness.expect("sortTargets(a, d, c, b, e)", List.of(e, b, c, d, a), Main.sortTargets(List.of(a, d, c, b, e))));
        Harness.check("input unchanged", () -> {
            List<Target> input = new ArrayList<>(List.of(a, b, c));
            Main.sortTargets(input);
            Harness.expect("the input list after sortTargets", List.of(a, b, c), input);
        });
        Harness.finish();
    }
}
