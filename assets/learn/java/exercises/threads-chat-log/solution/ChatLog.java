import java.util.ArrayList;
import java.util.List;

public class ChatLog {
    private final List<String> lines = new ArrayList<>();

    synchronized void add(String line) {
        lines.add(line);
    }

    synchronized List<String> snapshot() {
        return List.copyOf(lines);
    }
}
