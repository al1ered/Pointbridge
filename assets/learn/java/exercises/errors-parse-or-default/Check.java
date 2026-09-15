public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("valid numbers", () -> {
            Harness.expect("parseOrDefault(\"42\", 0)", 42, Main.parseOrDefault("42", 0));
            Harness.expect("parseOrDefault(\" -7 \", 0)", -7, Main.parseOrDefault(" -7 ", 0));
        });
        Harness.check("invalid text", () -> {
            Harness.expect("parseOrDefault(\"ten\", 5)", 5, Main.parseOrDefault("ten", 5));
            Harness.expect("parseOrDefault(\"\", 1)", 1, Main.parseOrDefault("", 1));
        });
        Harness.finish();
    }
}
