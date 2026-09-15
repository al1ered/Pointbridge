import java.util.List;

public class Check {
    public static void main(String[] args) {
        List<Waypoint> points = List.of(new Waypoint("base", List.of("home", "Safe")), new Waypoint("farm", List.of("food", "home")), new Waypoint("end", List.of()), new Waypoint("vault", List.of("SAFE", "loot")));
        Harness.check("flattens tags", () -> {
            List<String> tags = Main.allTags(points);
            Harness.expectTrue("allTags should contain \"loot\" and \"food\": " + Harness.show(tags), tags.contains("loot") && tags.contains("food"));
        });
        Harness.check("lower case and unique", () -> {
            List<String> tags = Main.allTags(points);
            Harness.expect("the number of tags", 4, tags.size());
            Harness.expectTrue("\"safe\" should appear once, lower-cased: " + Harness.show(tags), tags.contains("safe") && !tags.contains("Safe"));
        });
        Harness.check("sorted", () -> Harness.expect("allTags(points)", List.of("food", "home", "loot", "safe"), Main.allTags(points)));
        Harness.finish();
    }
}
