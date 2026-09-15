public class Check {
    public static void main(String[] args) {
        Harness.check("known difficulties", () -> {
            Harness.expectNear("damageMultiplier(\"peaceful\")", 0.0, Main.damageMultiplier("peaceful"), 1e-9);
            Harness.expectNear("damageMultiplier(\"easy\")", 0.5, Main.damageMultiplier("easy"), 1e-9);
            Harness.expectNear("damageMultiplier(\"normal\")", 1.0, Main.damageMultiplier("normal"), 1e-9);
            Harness.expectNear("damageMultiplier(\"hard\")", 1.5, Main.damageMultiplier("hard"), 1e-9);
        });
        Harness.check("any letter case", () -> {
            Harness.expectNear("damageMultiplier(\"HARD\")", 1.5, Main.damageMultiplier("HARD"), 1e-9);
            Harness.expectNear("damageMultiplier(\"Easy\")", 0.5, Main.damageMultiplier("Easy"), 1e-9);
        });
        Harness.check("unknown names", () -> {
            Harness.expectNear("damageMultiplier(\"nightmare\")", 1.0, Main.damageMultiplier("nightmare"), 1e-9);
            Harness.expectNear("damageMultiplier(\"\")", 1.0, Main.damageMultiplier(""), 1e-9);
        });
        Harness.finish();
    }
}
