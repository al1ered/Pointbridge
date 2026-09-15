import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

public class Main {
    static List<String> tail(Path file, int n) throws IOException {
        if (n <= 0 || !Files.exists(file)) return List.of();
        List<String> lines = Files.readAllLines(file);
        return List.copyOf(lines.subList(Math.max(0, lines.size() - n), lines.size()));
    }

    static long countMatching(Path file, String word) throws IOException {
        if (!Files.exists(file)) return 0;
        String wanted = word.toLowerCase(Locale.ROOT);
        try (Stream<String> lines = Files.lines(file)) {
            return lines.filter(l -> l.toLowerCase(Locale.ROOT).contains(wanted)).count();
        }
    }
}
