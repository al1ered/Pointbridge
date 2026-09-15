import java.util.ArrayList;
import java.util.List;

public class Main {
    static List<Integer> lengths(List<String> words) {
        List<Integer> out = new ArrayList<>();
        for (String w : words) out.add(w.length());
        return out;
    }

    static List<String> cleaned(List<String> lines) {
        List<String> out = new ArrayList<>();
        for (String l : lines) if (!l.isBlank()) out.add(l.trim());
        return out;
    }

    static List<Integer> parseAll(List<String> numbers) {
        List<Integer> out = new ArrayList<>();
        for (String n : numbers) out.add(Integer.valueOf(n));
        return out;
    }
}
