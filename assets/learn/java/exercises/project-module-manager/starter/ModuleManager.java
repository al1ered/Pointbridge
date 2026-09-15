import java.util.List;
import java.util.Map;
import java.util.Optional;

public class ModuleManager {
    void register(Module module) {
        // TODO
    }

    Optional<Module> find(String name) {
        return Optional.empty();
    }

    boolean toggle(String name) {
        return false;
    }

    int onKey(int key) {
        return 0;
    }

    List<Module> enabled() {
        return List.of();
    }

    Map<String, List<String>> byCategory() {
        return Map.of();
    }
}
