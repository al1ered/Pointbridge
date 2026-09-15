import java.util.List;
import java.util.Locale;

public class Main {
    static List<String> allTags(List<Waypoint> waypoints) {
        return waypoints.stream()
                .flatMap(w -> w.tags().stream())
                .map(t -> t.toLowerCase(Locale.ROOT))
                .distinct()
                .sorted()
                .toList();
    }
}
