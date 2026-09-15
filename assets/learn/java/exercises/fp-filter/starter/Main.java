import java.util.List;
import java.util.function.Predicate;

public class Main {
    static List<String> filter(List<String> items, Predicate<String> keep) {
        // TODO
        return items;
    }

    static Predicate<String> startsWithIgnoringCase(String prefix) {
        // TODO
        return s -> true;
    }

    static Predicate<String> all(List<Predicate<String>> rules) {
        // TODO
        return s -> false;
    }
}
