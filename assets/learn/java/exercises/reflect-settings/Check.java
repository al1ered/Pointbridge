import java.util.List;

public class Check {
    static class KillAura {
        @Setting(name = "Range", min = 1, max = 6)
        private double range = 4.0;

        @Setting(name = "CPS", min = 1, max = 20)
        private int cps = 25;

        @Setting(name = "FOV", min = 30, max = 360)
        float fov = 90f;

        private String mode = "Single";
        private double unannotated = 99;
    }

    public static void main(String[] args) {
        Harness.check("describes settings", () -> {
            List<String> lines = Main.describe(new KillAura());
            Harness.expect("number of lines", 3, lines.size());
            Harness.expectTrue("the lines should include \"Range: 4.0 (1.0..6.0)\": " + Harness.show(lines), lines.contains("Range: 4.0 (1.0..6.0)"));
            Harness.expectTrue("the lines should include \"CPS: 25.0 (1.0..20.0)\": " + Harness.show(lines), lines.contains("CPS: 25.0 (1.0..20.0)"));
        });
        Harness.check("sorted by name", () -> Harness.expect("describe(aura)", List.of("CPS: 25.0 (1.0..20.0)", "FOV: 90.0 (30.0..360.0)", "Range: 4.0 (1.0..6.0)"), Main.describe(new KillAura())));
        Harness.check("ignores other fields", () -> Harness.expectTrue("no line should mention 99", Main.describe(new KillAura()).stream().noneMatch(l -> l.contains("99"))));
        Harness.check("invalid values", () -> {
            Harness.expect("invalid(aura)", List.of("CPS"), Main.invalid(new KillAura()));
            KillAura fine = new KillAura();
            fine.fov = 20f;
            Harness.expect("invalid(aura with fov 20 and cps 25)", List.of("CPS", "FOV"), Main.invalid(fine));
        });
        Harness.finish();
    }
}
