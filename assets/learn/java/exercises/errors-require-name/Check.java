public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("valid names pass", () -> Main.requireName("KillAura"));
        Harness.check("missing names throw", () -> {
            Harness.expectThrows("requireName(null)", ModuleException.class, () -> Main.requireName(null));
            Harness.expectThrows("requireName(\"  \")", ModuleException.class, () -> Main.requireName("  "));
        });
        Harness.finish();
    }
}
