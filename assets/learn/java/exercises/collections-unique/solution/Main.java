import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class Main {
    static List<String> uniqueInOrder(List<String> items) {
        Set<String> seen = new HashSet<>();
        List<String> result = new ArrayList<>();
        for (String item : items) {
            if (seen.add(item.toLowerCase(Locale.ROOT))) result.add(item);
        }
        return result;
    }
}
