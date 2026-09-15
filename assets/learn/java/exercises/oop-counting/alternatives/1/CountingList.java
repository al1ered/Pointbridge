import java.util.Collection;
import java.util.LinkedList;
import java.util.List;

public class CountingList {
    private final List<String> items = new LinkedList<>();
    private int added;

    void add(String item) {
        items.add(item);
        added++;
    }

    void addAll(Collection<String> more) {
        for (String s : more) add(s);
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
