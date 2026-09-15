import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class Main {
    static List<String> byLength(List<String> names) {
        List<String> copy = new ArrayList<>(names);
        copy.sort(Comparator.comparingInt(String::length));
        return copy;
    }
}
