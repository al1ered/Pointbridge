import java.util.List;

public class Main {
    static List<Integer> lengths(List<String> words) {
        return words.stream().map(String::length).toList();
    }

    static List<String> cleaned(List<String> lines) {
        return lines.stream().map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    static List<Integer> parseAll(List<String> numbers) {
        return numbers.stream().map(Integer::parseInt).toList();
    }
}
