import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("bool setting", () -> {
            BoolSetting b = new BoolSetting("Criticals", false);
            Harness.expect("name()", "Criticals", b.name());
            b.toggle();
            Harness.expect("get() after toggle", true, b.get());
            Harness.expect("serialize()", "true", b.serialize());
            Harness.expect("deserialize(\"FALSE\")", true, b.deserialize("FALSE"));
            Harness.expect("get() after deserialize(\"FALSE\")", false, b.get());
            Harness.expect("deserialize(\"maybe\")", false, b.deserialize("maybe"));
            Harness.expect("get() after a rejected deserialize", false, b.get());
        });
        Harness.check("number clamps and snaps", () -> {
            NumberSetting n = new NumberSetting("Range", 4.0, 1.0, 6.0, 0.5);
            Harness.expectNear("get()", 4.0, n.get(), 1e-9);
            n.set(2.3);
            Harness.expectNear("get() after set(2.3) with step 0.5", 2.5, n.get(), 1e-9);
            n.set(99);
            Harness.expectNear("get() after set(99)", 6.0, n.get(), 1e-9);
            n.set(-4);
            Harness.expectNear("get() after set(-4)", 1.0, n.get(), 1e-9);
            Harness.expectNear("constructor value 3.74 is snapped", 3.5, new NumberSetting("x", 3.74, 1, 6, 0.5).get(), 1e-9);
        });
        Harness.check("number text", () -> {
            NumberSetting n = new NumberSetting("Horizontal", 0.5, 0, 1, 0.05);
            NumberSetting copy = new NumberSetting("Horizontal", 0, 0, 1, 0.05);
            n.set(0.35);
            Harness.expect("deserialize(serialize())", true, copy.deserialize(n.serialize()));
            Harness.expectNear("round-tripped value", 0.35, copy.get(), 1e-9);
            Harness.expect("deserialize(\"fast\")", false, copy.deserialize("fast"));
            Harness.expectNear("get() after a rejected deserialize", 0.35, copy.get(), 1e-9);
        });
        Harness.check("mode setting", () -> {
            ModeSetting m = new ModeSetting("Mode", List.of("Single", "Switch", "Multi"), "switch");
            Harness.expect("get() for a constructor value in another case", "Switch", m.get());
            m.cycle();
            Harness.expect("get() after cycle()", "Multi", m.get());
            m.cycle();
            Harness.expect("get() after cycling past the end", "Single", m.get());
            Harness.expectThrows("set(\"Legit\")", IllegalArgumentException.class, () -> m.set("Legit"));
            Harness.expect("deserialize(\"MULTI\")", true, m.deserialize("MULTI"));
            Harness.expect("serialize()", "Multi", m.serialize());
            Harness.expect("deserialize(\"Legit\")", false, m.deserialize("Legit"));
        });
        Harness.check("deserialize uses the rules", () -> {
            NumberSetting n = new NumberSetting("CPS", 10, 1, 20, 1);
            Harness.expect("deserialize(\"999\")", true, n.deserialize("999"));
            Harness.expectNear("get() after deserialize(\"999\")", 20, n.get(), 1e-9);
            Harness.expect("deserialize(\"7.6\")", true, n.deserialize(" 7.6 "));
            Harness.expectNear("get() after deserialize(\"7.6\")", 8, n.get(), 1e-9);
        });
        Harness.finish();
    }
}
