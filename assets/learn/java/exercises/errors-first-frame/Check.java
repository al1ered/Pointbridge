public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("finds the first frame", () -> {
            String trace = "java.lang.NullPointerException: target\n\tat nilware.nil.module.KillAura.onTick(KillAura.java:42)\n\tat nilware.nil.event.Bus.post(Bus.java:17)";
            Harness.expect("firstFrame(a two-frame trace)", "at nilware.nil.module.KillAura.onTick(KillAura.java:42)", Main.firstFrame(trace));
        });
        Harness.check("no frames", () -> {
            Harness.expect("firstFrame(\"just a message\")", null, Main.firstFrame("just a message"));
        });
        Harness.finish();
    }
}
