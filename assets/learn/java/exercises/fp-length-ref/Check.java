public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("measures strings", () -> {
            Harness.expect("lengthOf().apply(\"steve\")", 5, Main.lengthOf().apply("steve"));
            Harness.expect("lengthOf().apply(\"\")", 0, Main.lengthOf().apply(""));
        });
        Harness.finish();
    }
}
