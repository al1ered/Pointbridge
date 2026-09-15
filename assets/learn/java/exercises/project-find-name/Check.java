public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("finds regardless of case", () -> {
            Harness.expect("findIgnoringCase([KillAura, Sprint], \"killaura\")", "KillAura", Main.findIgnoringCase(java.util.List.of("KillAura", "Sprint"), "killaura"));
        });
        Harness.check("unknown names", () -> {
            Harness.expect("findIgnoringCase([KillAura], \"fly\")", null, Main.findIgnoringCase(java.util.List.of("KillAura"), "fly"));
        });
        Harness.finish();
    }
}
