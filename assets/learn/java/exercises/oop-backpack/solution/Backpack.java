import java.util.ArrayList;
import java.util.List;

public class Backpack {
    private final List<String> items = new ArrayList<>();

    void add(String item) {
        items.add(item);
    }

    int size() {
        return items.size();
    }

    boolean has(String item) {
        return items.contains(item);
    }
}
