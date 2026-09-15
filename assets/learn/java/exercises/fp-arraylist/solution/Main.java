import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

public class Main {
    static String arraylist(List<ModuleInfo> modules) {
        return modules.stream()
                .filter(ModuleInfo::enabled)
                .map(ModuleInfo::name)
                .sorted(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()))
                .collect(Collectors.joining("\n"));
    }
}
