import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class Check {
    static class Module {
        private String name = "base";
        private boolean enabled = true;
        static int instances = 7;
    }

    static class Velocity extends Module {
        private String name = "Velocity";
        private double horizontal = 0.5;
        int vertical = 1;
        static final String CATEGORY = "Combat";
    }

    public static void main(String[] args) {
        Harness.check("private fields", () -> {
            Map<String, Object> values = Main.fieldValues(new Velocity());
            Harness.expect("horizontal", 0.5, values.get("horizontal"));
            Harness.expect("vertical", 1, values.get("vertical"));
        });
        Harness.check("static fields skipped", () -> {
            Map<String, Object> values = Main.fieldValues(new Velocity());
            Harness.expectTrue("static fields should be left out: " + values.keySet(), !values.containsKey("CATEGORY") && !values.containsKey("instances"));
        });
        Harness.check("superclass fields", () -> {
            Map<String, Object> values = Main.fieldValues(new Velocity());
            Harness.expect("enabled (from Module)", true, values.get("enabled"));
            Harness.expect("name (declared in both, subclass wins)", "Velocity", values.get("name"));
        });
        Harness.check("sorted by name", () -> Harness.expect("the key order", List.of("enabled", "horizontal", "name", "vertical"), new ArrayList<>(Main.fieldValues(new Velocity()).keySet())));
        Harness.finish();
    }
}
