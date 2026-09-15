public class Check {
    static final String CHAIN = """
            java.lang.RuntimeException: Failed to load module config
            \tat nilware.nil.config.ConfigManager.load(ConfigManager.java:88)
            \tat nilware.nil.NilClient.onInitializeClient(NilClient.java:31)
            Caused by: java.lang.IllegalStateException: setting read failed
            \tat nilware.nil.config.Settings.read(Settings.java:20)
            \t... 2 more
            Caused by: java.lang.NumberFormatException: For input string: "fast"
            \tat java.base/java.lang.NumberFormatException.forInputString(NumberFormatException.java:67)
            \tat java.base/java.lang.Integer.parseInt(Integer.java:661)
            \tat nilware.nil.config.NumberSetting.read(NumberSetting.java:42)
            \t... 3 more
            """;

    public static void main(String[] args) {
        Harness.check("root cause of a chain", () -> Harness.expect("rootCause(chain)", "java.lang.NumberFormatException: For input string: \"fast\"", Main.rootCause(CHAIN)));
        Harness.check("no cause", () -> Harness.expect("rootCause(single)", "java.lang.NullPointerException: target is null", Main.rootCause("  java.lang.NullPointerException: target is null\n    at a.B.c(B.java:1)\n")));
        Harness.check("first project frame", () -> Harness.expect("firstFrame(chain, \"nilware.nil.config.\")", "nilware.nil.config.ConfigManager.load(ConfigManager.java:88)", Main.firstFrame(CHAIN, "nilware.nil.config.")));
        Harness.check("module prefixes and none", () -> {
            Harness.expect("firstFrame(chain, \"java.lang.Integer\")", "java.base/java.lang.Integer.parseInt(Integer.java:661)", Main.firstFrame(CHAIN, "java.lang.Integer"));
            Harness.expect("firstFrame(chain, \"net.minecraft.\")", null, Main.firstFrame(CHAIN, "net.minecraft."));
        });
        Harness.finish();
    }
}
