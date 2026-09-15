import java.util.Map;

public class Check {
    static void expectError(String text, int line) {
        try {
            Main.parse(text);
            Harness.fail("parse(" + Harness.show(text) + ") should throw IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            Harness.expectTrue("the message should contain \"line " + line + "\", it was: " + e.getMessage(), e.getMessage() != null && e.getMessage().contains("line " + line));
        }
    }

    public static void main(String[] args) {
        Harness.check("keys and values", () -> Harness.expect("parse(\"theme = lain\\n  fps=144  \")", Map.of("theme", "lain", "fps", "144"), Main.parse("theme = lain\n  fps=144  ")));
        Harness.check("comments and blanks", () -> Harness.expect("parse(comments and blank lines)", Map.of("a", "1"), Main.parse("# header\n\n   \n  # indented comment\na = 1\n")));
        Harness.check("sections", () -> {
            String text = "theme = lain\n[killaura]\nrange = 4.0\nmode = Single\n[ velocity ]\nhorizontal = 0.5\nrange = 1";
            Harness.expect("parse(sections)", Map.of("theme", "lain", "killaura.range", "4.0", "killaura.mode", "Single", "velocity.horizontal", "0.5", "velocity.range", "1"), Main.parse(text));
            Harness.expect("parse(duplicate key)", Map.of("a", "2"), Main.parse("a = 1\na = 2"));
        });
        Harness.check("values with equals", () -> Harness.expect("parse(\"url = https://x.y/?a=b\")", Map.of("url", "https://x.y/?a=b"), Main.parse("url = https://x.y/?a=b")));
        Harness.check("errors name the line", () -> {
            expectError("a = 1\n\nthis is not valid", 3);
            expectError("[s]\n = value", 2);
        });
        Harness.finish();
    }
}
