import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("last lines", () -> {
            Path file = Files.createTempFile("learn-log-", ".log");
            Files.writeString(file, "one\ntwo\nthree\nfour\nfive\n");
            Harness.expect("tail(log, 2)", List.of("four", "five"), Main.tail(file, 2));
            Harness.expect("tail(log, 5)", List.of("one", "two", "three", "four", "five"), Main.tail(file, 5));
        });
        Harness.check("short files and edge cases", () -> {
            Path file = Files.createTempFile("learn-log-", ".log");
            Files.writeString(file, "only line");
            Harness.expect("tail(one line, 10)", List.of("only line"), Main.tail(file, 10));
            Harness.expect("tail(one line, 0)", List.of(), Main.tail(file, 0));
            Harness.expect("tail(missing file, 3)", List.of(), Main.tail(file.resolveSibling("missing-" + System.nanoTime() + ".log"), 3));
        });
        Harness.check("counts matching lines", () -> {
            Path file = Files.createTempFile("learn-log-", ".log");
            Files.writeString(file, "[INFO] started\n[ERROR] mixin failed\n[warn] slow tick\n[error] config broken\n");
            Harness.expect("countMatching(log, \"error\")", 2L, Main.countMatching(file, "error"));
            Harness.expect("countMatching(missing, \"error\")", 0L, Main.countMatching(file.resolveSibling("missing-" + System.nanoTime() + ".log"), "error"));
        });
        Harness.finish();
    }
}
