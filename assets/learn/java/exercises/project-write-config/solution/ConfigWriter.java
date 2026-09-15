import java.util.Map;
import java.util.TreeMap;

public class ConfigWriter {
    static String write(Map<String, String> values) {
        TreeMap<String, String> top = new TreeMap<>();
        TreeMap<String, TreeMap<String, String>> sections = new TreeMap<>();
        values.forEach((key, value) -> {
            int dot = key.indexOf('.');
            if (dot < 0) top.put(key, value);
            else sections.computeIfAbsent(key.substring(0, dot), s -> new TreeMap<>()).put(key.substring(dot + 1), value);
        });
        StringBuilder out = new StringBuilder();
        top.forEach((k, v) -> out.append(k).append(" = ").append(v).append('\n'));
        sections.forEach((section, keys) -> {
            if (!out.isEmpty()) out.append('\n');
            out.append('[').append(section).append("]\n");
            keys.forEach((k, v) -> out.append(k).append(" = ").append(v).append('\n'));
        });
        return out.toString();
    }
}
