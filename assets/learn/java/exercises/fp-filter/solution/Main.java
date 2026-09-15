import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

public class Main {
    static List<String> filter(List<String> items, Predicate<String> keep) {
        List<String> out = new ArrayList<>();
        for (String item : items) {
            if (keep.test(item)) out.add(item);
        }
        return out;
    }

    static Predicate<String> startsWithIgnoringCase(String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return s -> s.toLowerCase(Locale.ROOT).startsWith(p);
    }

    static Predicate<String> all(List<Predicate<String>> rules) {
        Predicate<String> combined = s -> true;
        for (Predicate<String> rule : rules) combined = combined.and(rule);
        return combined;
    }
}
