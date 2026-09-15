import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

public class CountingList {
    private final List<String> items = new ArrayList<>();
    private int added;

    void add(String item) {
        items.add(item);
        added++;
    }

    void addAll(Collection<String> more) {
        items.addAll(more);
        added += more.size();
    }

    String get(int index) {
        return items.get(index);
    }

    int size() {
        return items.size();
    }

    boolean remove(String item) {
        return items.remove(item);
    }

    int addedCount() {
        return added;
    }
}
