public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("true and on", () -> {
            Harness.expect("parseBool(\"true\")", true, Main.parseBool("true"));
            Harness.expect("parseBool(\" ON \")", true, Main.parseBool(" ON "));
        });
        Harness.check("false and off", () -> {
            Harness.expect("parseBool(\"False\")", false, Main.parseBool("False"));
            Harness.expect("parseBool(\"off\")", false, Main.parseBool("off"));
        });
        Harness.check("rejects other text", () -> {
            Harness.expectThrows("parseBool(\"maybe\")", IllegalArgumentException.class, () -> Main.parseBool("maybe"));
        });
        Harness.finish();
    }
}
