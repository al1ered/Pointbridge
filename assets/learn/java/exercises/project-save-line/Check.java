public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("writes a line", () -> {
            Harness.expect("saveLine(\"KillAura\", true, 82)", "KillAura|true|82", Main.saveLine("KillAura", true, 82));
        });
        Harness.check("reads enabled back", () -> {
            Harness.expect("enabledFrom(\"KillAura|true|82\")", true, Main.enabledFrom("KillAura|true|82"));
            Harness.expect("enabledFrom(\"Sprint|false|0\")", false, Main.enabledFrom("Sprint|false|0"));
            Harness.expect("enabledFrom(\"broken line\")", false, Main.enabledFrom("broken line"));
        });
        Harness.finish();
    }
}
