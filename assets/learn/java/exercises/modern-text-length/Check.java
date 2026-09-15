public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("strings", () -> {
            Harness.expect("textLength(\"steve\")", 5, Main.textLength("steve"));
            Harness.expect("textLength(\"\")", 0, Main.textLength(""));
        });
        Harness.check("everything else", () -> {
            Harness.expect("textLength(42)", -1, Main.textLength(42));
            Harness.expect("textLength(null)", -1, Main.textLength(null));
        });
        Harness.finish();
    }
}
