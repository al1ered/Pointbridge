import java.util.Arrays;
import java.util.NoSuchElementException;

public class ArrayStack<T> {
    private Object[] items = new Object[4];
    private int size;

    void push(T item) {
        if (size == items.length) items = Arrays.copyOf(items, items.length * 2);
        items[size++] = item;
    }

    @SuppressWarnings("unchecked")
    T pop() {
        if (size == 0) throw new NoSuchElementException("stack is empty");
        T item = (T) items[--size];
        items[size] = null;
        return item;
    }

    @SuppressWarnings("unchecked")
    T peek() {
        if (size == 0) throw new NoSuchElementException("stack is empty");
        return (T) items[size - 1];
    }

    int size() {
        return size;
    }

    boolean isEmpty() {
        return size == 0;
    }
}
