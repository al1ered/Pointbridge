public class Check {
    static IllegalArgumentException thrown(String text) {
        try {
            Main.parsePort(text);
        } catch (IllegalArgumentException e) {
            return e;
        }
        throw new Harness.Failure("parsePort(\"" + text + "\") should throw IllegalArgumentException, but it returned normally");
    }

    public static void main(String[] args) {
        Harness.check("valid ports", () -> {
            Harness.expect("parsePort(\"25565\")", 25565, Main.parsePort("25565"));
            Harness.expect("parsePort(\" 1 \")", 1, Main.parsePort(" 1 "));
            Harness.expect("parsePort(\"65535\")", 65535, Main.parsePort("65535"));
        });
        Harness.check("out of range", () -> {
            for (String text : new String[]{"0", "65536", "-80"}) thrown(text);
        });
        Harness.check("not a number", () -> {
            IllegalArgumentException e = thrown("mc.server");
            Harness.expectTrue("the cause should be a NumberFormatException, it was: " + e.getCause(), e.getCause() instanceof NumberFormatException);
        });
        Harness.check("message names the input", () -> {
            for (String text : new String[]{"0", "65536", "mc.server"}) {
                IllegalArgumentException e = thrown(text);
                Harness.expectTrue("the message for \"" + text + "\" should contain it, it was: " + e.getMessage(), e.getMessage() != null && e.getMessage().contains(text));
            }
        });
        Harness.finish();
    }
}
