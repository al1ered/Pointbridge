public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("splits at the first =", () -> {
            Harness.expect("keyValue(\" range = 4.2 \")", java.util.List.of("range", "4.2"), java.util.Arrays.asList(Main.keyValue(" range = 4.2 ")));
            Harness.expect("keyValue(\"motd=a=b\")", java.util.List.of("motd", "a=b"), java.util.Arrays.asList(Main.keyValue("motd=a=b")));
        });
        Harness.check("bad lines", () -> {
            Harness.expect("keyValue(\"no equals\")", null, Main.keyValue("no equals"));
            Harness.expect("keyValue(\" = 3\")", null, Main.keyValue(" = 3"));
        });
        Harness.finish();
    }
}
