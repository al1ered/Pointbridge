import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class Main {
    static List<Target> sortTargets(List<Target> targets) {
        List<Target> sorted = new ArrayList<>(targets);
        sorted.sort(Comparator.comparingDouble(Target::distance).thenComparingDouble(Target::health).thenComparing(Target::name));
        return sorted;
    }
}
