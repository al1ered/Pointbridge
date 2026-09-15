import java.util.List;

public class Main {
    static List<Target> sortTargets(List<Target> targets) {
        return targets.stream().sorted((a, b) -> {
            int c = Double.compare(a.distance(), b.distance());
            if (c != 0) return c;
            c = Double.compare(a.health(), b.health());
            return c != 0 ? c : a.name().compareTo(b.name());
        }).toList();
    }
}
