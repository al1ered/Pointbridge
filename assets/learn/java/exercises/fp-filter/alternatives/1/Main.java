import java.util.List;
import java.util.function.Predicate;

public class Main {
    static List<String> filter(List<String> items, Predicate<String> keep) {
        return items.stream().filter(keep).toList();
    }

    static Predicate<String> startsWithIgnoringCase(String prefix) {
        return s -> s.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    static Predicate<String> all(List<Predicate<String>> rules) {
        return s -> rules.stream().allMatch(r -> r.test(s));
    }
}
