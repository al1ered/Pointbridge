import java.util.List;
import java.util.Optional;

public class Main {
    static Optional<Target> nearest(List<Target> targets) {
        Target best = null;
        for (Target t : targets) {
            if (best == null || t.distance() < best.distance()) best = t;
        }
        return Optional.ofNullable(best);
    }

    static String nameOrNone(Optional<Target> target) {
        return target.isPresent() ? target.get().name() : "none";
    }

    static Optional<Target> nearestWithin(List<Target> targets, double range) {
        Optional<Target> n = nearest(targets);
        return n.isPresent() && n.get().distance() <= range ? n : Optional.empty();
    }
}
