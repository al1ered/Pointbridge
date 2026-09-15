import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class Main {
    static void saveAtomically(Path file, String text) throws IOException {
        // TODO: a crash here leaves a half-written file
        Files.writeString(file, text);
    }

    static String readOrDefault(Path file, String fallback) throws IOException {
        // TODO
        return Files.readString(file);
    }
}
