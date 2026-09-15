import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

public class Main {
    static List<String> lastThree(List<String> messages) {
        ArrayDeque<String> window = new ArrayDeque<>();
        for (String m : messages) {
            window.addLast(m);
            if (window.size() > 3) window.pollFirst();
        }
        return new ArrayList<>(window);
    }
}
