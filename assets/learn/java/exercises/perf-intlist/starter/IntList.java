import java.util.ArrayList;
import java.util.List;

public class IntList {
    private final List<Integer> values = new ArrayList<>();

    IntList() {
    }

    IntList(int capacity) {
    }

    void add(int value) {
        values.add(value);
    }

    int get(int index) {
        return values.get(index);
    }

    int size() {
        return values.size();
    }

    long sum() {
        long s = 0;
        for (int v : values) s += v;
        return s;
    }

    int[] toArray() {
        return values.stream().mapToInt(Integer::intValue).toArray();
    }
}
