import java.util.ArrayList;
import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("stores values", () -> {
            Waypoint w = new Waypoint("base", List.of("home", "safe"));
            Harness.expect("name()", "base", w.name());
            Harness.expect("tags()", List.of("home", "safe"), w.tags());
        });
        Harness.check("copies the input list", () -> {
            List<String> tags = new ArrayList<>(List.of("home"));
            Waypoint w = new Waypoint("base", tags);
            tags.add("changed");
            Harness.expect("tags() after changing the original list", List.of("home"), w.tags());
        });
        Harness.check("tags can't be changed through the getter", () -> {
            Waypoint w = new Waypoint("base", new ArrayList<>(List.of("home")));
            try {
                w.tags().add("sneaky");
            } catch (UnsupportedOperationException expected) {
                // fine: unmodifiable
            }
            Harness.expect("tags() after trying to add through tags()", List.of("home"), w.tags());
        });
        Harness.check("withName", () -> {
            Waypoint w = new Waypoint("base", List.of("home"));
            Waypoint renamed = w.withName("mine");
            Harness.expectTrue("withName should return a different Waypoint object", renamed != w);
            Harness.expect("renamed.name()", "mine", renamed.name());
            Harness.expect("renamed.tags()", List.of("home"), renamed.tags());
            Harness.expect("original name() after withName", "base", w.name());
        });
        Harness.finish();
    }
}
