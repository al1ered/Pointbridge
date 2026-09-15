import java.util.LinkedHashMap;
import java.util.Map;

public class Main {
    static Map<String, String> parse(String text) {
        Map<String, String> values = new LinkedHashMap<>();
        String section = "";
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1).strip();
                continue;
            }
            int eq = line.indexOf('=');
            if (eq < 0) throw new IllegalArgumentException("line " + (i + 1) + ": expected key = value");
            String key = line.substring(0, eq).strip();
            if (key.isEmpty()) throw new IllegalArgumentException("line " + (i + 1) + ": empty key");
            values.put(section.isEmpty() ? key : section + "." + key, line.substring(eq + 1).strip());
        }
        return values;
    }
}
