import java.util.List;

public class Main {
    static List<String> upperNames(List<String> names) {
        return names.stream().map(String::toUpperCase).toList();
    }
}
