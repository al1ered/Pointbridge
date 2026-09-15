import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

public class Check {
    public static void main(String[] args) {
        Harness.check("writes the text", () -> {
            Path dir = Files.createTempDirectory("learn-save-");
            Path file = dir.resolve("nil.json");
            Main.saveAtomically(file, "{\"range\": 4}");
            Harness.expect("the file's text", "{\"range\": 4}", Files.readString(file));
        });
        Harness.check("replaces existing files", () -> {
            Path dir = Files.createTempDirectory("learn-save-");
            Path file = dir.resolve("nil.json");
            Files.writeString(file, "old contents that are longer than the new ones");
            Main.saveAtomically(file, "new");
            Harness.expect("the file's text after saving over it", "new", Files.readString(file));
        });
        Harness.check("creates folders", () -> {
            Path dir = Files.createTempDirectory("learn-save-");
            Path file = dir.resolve("config/nil/keybinds.json");
            Main.saveAtomically(file, "{}");
            Harness.expect("the text in a new nested folder", "{}", Files.readString(file));
        });
        Harness.check("no leftovers", () -> {
            Path dir = Files.createTempDirectory("learn-save-");
            Path file = dir.resolve("nil.json");
            Main.saveAtomically(file, "one");
            Main.saveAtomically(file, "two");
            try (Stream<Path> list = Files.list(dir)) {
                Harness.expect("the files left in the folder", List.of("nil.json"), list.map(p -> p.getFileName().toString()).toList());
            }
        });
        Harness.check("read or default", () -> {
            Path dir = Files.createTempDirectory("learn-save-");
            Harness.expect("readOrDefault(missing, \"{}\")", "{}", Main.readOrDefault(dir.resolve("missing.json"), "{}"));
            Files.writeString(dir.resolve("there.json"), "[1]");
            Harness.expect("readOrDefault(existing, \"{}\")", "[1]", Main.readOrDefault(dir.resolve("there.json"), "{}"));
        });
        Harness.finish();
    }
}
