import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class Main {
    static int countNonBlank(Path file) throws IOException {
        int count = 0;
        for (String line : Files.readAllLines(file)) {
            if (!line.isBlank()) count++;
        }
        return count;
    }
}
