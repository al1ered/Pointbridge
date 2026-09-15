import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class Waypoint {
    private final String name;
    private final List<String> tags;

    Waypoint(String name, List<String> tags) {
        this.name = name;
        this.tags = new ArrayList<>(tags);
    }

    String name() {
        return name;
    }

    List<String> tags() {
        return Collections.unmodifiableList(tags);
    }

    Waypoint withName(String name) {
        return new Waypoint(name, tags);
    }
}
