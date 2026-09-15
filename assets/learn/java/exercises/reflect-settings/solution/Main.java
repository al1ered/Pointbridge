import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class Main {
    private static Map<String, double[]> settings(Object module) {
        Map<String, double[]> found = new TreeMap<>();
        for (Field field : module.getClass().getDeclaredFields()) {
            Setting s = field.getAnnotation(Setting.class);
            if (s == null) continue;
            field.setAccessible(true);
            try {
                double value = ((Number) field.get(module)).doubleValue();
                found.put(s.name(), new double[]{value, s.min(), s.max()});
            } catch (IllegalAccessException e) {
                throw new RuntimeException(e);
            }
        }
        return found;
    }

    static List<String> describe(Object module) {
        List<String> lines = new ArrayList<>();
        settings(module).forEach((name, v) -> lines.add(name + ": " + v[0] + " (" + v[1] + ".." + v[2] + ")"));
        return lines;
    }

    static List<String> invalid(Object module) {
        List<String> names = new ArrayList<>();
        settings(module).forEach((name, v) -> {
            if (v[0] < v[1] || v[0] > v[2]) names.add(name);
        });
        return names;
    }
}
