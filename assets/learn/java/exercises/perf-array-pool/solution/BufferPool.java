import java.util.ArrayDeque;

public class BufferPool {
    private final ArrayDeque<int[]> free = new ArrayDeque<>();

    int[] take() {
        int[] buffer = free.poll();
        return buffer != null ? buffer : new int[16];
    }

    void give(int[] buffer) {
        free.push(buffer);
    }
}
