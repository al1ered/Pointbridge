import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

public class ModuleManager {
    private final Map<String, Module> modules = new LinkedHashMap<>();

    private static String key(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }

    void register(Module module) {
        if (modules.putIfAbsent(key(module.name()), module) != null) throw new IllegalArgumentException("Duplicate module " + module.name());
    }

    Optional<Module> find(String name) {
        return Optional.ofNullable(modules.get(key(name)));
    }

    boolean toggle(String name) {
        Module m = find(name).orElseThrow(() -> new IllegalArgumentException("No module named " + name));
        m.toggle();
        return m.isEnabled();
    }

    int onKey(int key) {
        if (key == -1) return 0;
        int toggled = 0;
        for (Module m : modules.values()) {
            if (m.key() == key) {
                m.toggle();
                toggled++;
            }
        }
        return toggled;
    }

    List<Module> enabled() {
        List<Module> on = new ArrayList<>();
        for (Module m : modules.values()) if (m.isEnabled()) on.add(m);
        on.sort(Comparator.comparing(Module::name, String.CASE_INSENSITIVE_ORDER));
        return on;
    }

    Map<String, List<String>> byCategory() {
        Map<String, List<String>> groups = new TreeMap<>();
        for (Module m : modules.values()) groups.computeIfAbsent(m.category(), c -> new ArrayList<>()).add(m.name());
        groups.values().forEach(names -> names.sort(String.CASE_INSENSITIVE_ORDER));
        return groups;
    }
}
