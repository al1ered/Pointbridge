import java.util.LinkedHashMap;
import java.util.Map;

public class Check {
    public static void main(String[] args) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("velocity.horizontal", "0.5");
        values.put("theme", "lain");
        values.put("killaura.range", "4.0");
        values.put("killaura.mode", "Single");
        values.put("fps", "144");
        values.put("hud.arraylist.color", "#00FF41");
        Harness.check("round trip", () -> Harness.expect("ConfigParser.parse(write(values))", values, ConfigParser.parse(ConfigWriter.write(values))));
        Harness.check("empty map", () -> Harness.expect("ConfigParser.parse(write({}))", Map.of(), ConfigParser.parse(ConfigWriter.write(Map.of()))));
        Harness.check("exact layout", () -> Harness.expectText("write(values)",
                "fps = 144\ntheme = lain\n\n[hud]\narraylist.color = #00FF41\n\n[killaura]\nmode = Single\nrange = 4.0\n\n[velocity]\nhorizontal = 0.5", ConfigWriter.write(values)));
        Harness.finish();
    }
}
