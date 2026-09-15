import java.util.List;

public class Waypoint {
    private String name;
    private List<String> tags;

    Waypoint(String name, List<String> tags) {
        this.name = name;
        this.tags = tags;
    }

    String name() {
        return name;
    }

    List<String> tags() {
        return tags;
    }

    Waypoint withName(String name) {
        this.name = name;
        return this;
    }
}
