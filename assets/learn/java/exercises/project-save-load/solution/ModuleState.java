import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class ModuleState {
    static String save(List<SavedModule> modules) {
        List<String> lines = new ArrayList<>();
        for (SavedModule m : modules) {
            List<String> pairs = new ArrayList<>();
            m.settings().forEach((k, v) -> pairs.add(k + "=" + v));
            lines.add(m.name() + "|" + m.isEnabled() + "|" + m.key() + "|" + String.join(";", pairs));
        }
        return String.join("\n", lines);
    }

    static int load(String text, List<SavedModule> modules) {
        Map<String, SavedModule> byName = new HashMap<>();
        for (SavedModule m : modules) byName.put(m.name(), m);
        int updated = 0;
        for (String line : text.split("\n")) {
            String[] parts = line.split("\\|", -1);
            if (parts.length != 4) continue;
            SavedModule m = byName.get(parts[0]);
            if (m == null) continue;
            boolean enabled;
            if (parts[1].equals("true")) enabled = true;
            else if (parts[1].equals("false")) enabled = false;
            else continue;
            int key;
            try {
                key = Integer.parseInt(parts[2]);
            } catch (NumberFormatException e) {
                continue;
            }
            m.setEnabled(enabled);
            m.setKey(key);
            if (!parts[3].isEmpty()) {
                for (String pair : parts[3].split(";")) {
                    int eq = pair.indexOf('=');
                    if (eq <= 0) continue;
                    String name = pair.substring(0, eq);
                    if (m.settings().containsKey(name)) m.settings().put(name, pair.substring(eq + 1));
                }
            }
            updated++;
        }
        return updated;
    }
}
