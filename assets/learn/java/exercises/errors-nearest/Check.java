import java.util.List;
import java.util.Optional;

public class Check {
    public static void main(String[] args) {
        List<Target> targets = List.of(new Target("zombie", 7), new Target("creeper", 2.5), new Target("skeleton", 12));
        Harness.check("nearest", () -> Harness.expect("nearest(targets)", Optional.of(new Target("creeper", 2.5)), Main.nearest(targets)));
        Harness.check("empty list", () -> Harness.expect("nearest([])", Optional.empty(), Main.nearest(List.of())));
        Harness.check("name or none", () -> {
            Harness.expect("nameOrNone(Optional.of(creeper))", "creeper", Main.nameOrNone(Optional.of(new Target("creeper", 1))));
            Harness.expect("nameOrNone(Optional.empty())", "none", Main.nameOrNone(Optional.empty()));
        });
        Harness.check("within range", () -> {
            Harness.expect("nearestWithin(targets, 3)", Optional.of(new Target("creeper", 2.5)), Main.nearestWithin(targets, 3));
            Harness.expect("nearestWithin(targets, 2.5)", Optional.of(new Target("creeper", 2.5)), Main.nearestWithin(targets, 2.5));
            Harness.expect("nearestWithin(targets, 2)", Optional.empty(), Main.nearestWithin(targets, 2));
            Harness.expect("nearestWithin([], 100)", Optional.empty(), Main.nearestWithin(List.of(), 100));
        });
        Harness.finish();
    }
}
