import java.util.Comparator;
import java.util.List;
import java.util.Optional;

public class Main {
    static Optional<Target> nearest(List<Target> targets) {
        return targets.stream().min(Comparator.comparingDouble(Target::distance));
    }

    static String nameOrNone(Optional<Target> target) {
        return target.map(Target::name).orElse("none");
    }

    static Optional<Target> nearestWithin(List<Target> targets, double range) {
        return nearest(targets).filter(t -> t.distance() <= range);
    }
}
