import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

public class Main {
    static List<String> allTags(List<Waypoint> waypoints) {
        TreeSet<String> tags = new TreeSet<>();
        for (Waypoint w : waypoints) for (String t : w.tags()) tags.add(t.toLowerCase());
        return new ArrayList<>(tags);
    }
}
