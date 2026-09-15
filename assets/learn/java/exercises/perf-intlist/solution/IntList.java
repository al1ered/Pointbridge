import java.util.Arrays;

public class IntList {
    private int[] data;
    private int size;

    IntList() {
        this(10);
    }

    IntList(int capacity) {
        data = new int[Math.max(0, capacity)];
    }

    void add(int value) {
        if (size == data.length) data = Arrays.copyOf(data, Math.max(4, data.length * 2));
        data[size++] = value;
    }

    int get(int index) {
        if (index < 0 || index >= size) throw new IndexOutOfBoundsException("index " + index + ", size " + size);
        return data[index];
    }

    int size() {
        return size;
    }

    long sum() {
        long s = 0;
        for (int i = 0; i < size; i++) s += data[i];
        return s;
    }

    int[] toArray() {
        return Arrays.copyOf(data, size);
    }
}
