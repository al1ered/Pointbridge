import java.util.List;
import java.util.Map;

public class Check {
    static List<SavedModule> fresh() {
        SavedModule aura = new SavedModule("KillAura");
        aura.settings().put("range", "4.0");
        aura.settings().put("mode", "Single");
        SavedModule velocity = new SavedModule("Velocity");
        velocity.settings().put("horizontal", "0.0");
        SavedModule zoom = new SavedModule("Zoom");
        return List.of(aura, velocity, zoom);
    }

    public static void main(String[] args) {
        Harness.check("save format", () -> {
            List<SavedModule> modules = fresh();
            modules.get(0).setEnabled(true);
            modules.get(0).setKey(82);
            modules.get(1).settings().put("horizontal", "0.5");
            Harness.expectText("save(modules)", "KillAura|true|82|range=4.0;mode=Single\nVelocity|false|-1|horizontal=0.5\nZoom|false|-1|", ModuleState.save(modules));
        });
        Harness.check("round trip", () -> {
            List<SavedModule> before = fresh();
            before.get(0).setEnabled(true);
            before.get(0).settings().put("mode", "Switch");
            before.get(2).setKey(67);
            String text = ModuleState.save(before);
            List<SavedModule> after = fresh();
            Harness.expect("load(saved text) updated modules", 3, ModuleState.load(text, after));
            Harness.expect("KillAura enabled", true, after.get(0).isEnabled());
            Harness.expect("KillAura mode", "Switch", after.get(0).settings().get("mode"));
            Harness.expect("Zoom key", 67, after.get(2).key());
            Harness.expectText("saving again gives the same text", text, ModuleState.save(after));
        });
        Harness.check("unknown modules and settings", () -> {
            List<SavedModule> modules = fresh();
            int n = ModuleState.load("FlyHack|true|70|speed=9\nVelocity|true|-1|horizontal=0.2;vertical=1.0", modules);
            Harness.expect("load(...) updated modules", 1, n);
            Harness.expect("Velocity settings", Map.of("horizontal", "0.2"), modules.get(1).settings());
            Harness.expect("Velocity enabled", true, modules.get(1).isEnabled());
        });
        Harness.check("malformed lines", () -> {
            List<SavedModule> modules = fresh();
            String text = "KillAura|yes|82|range=5.0\nZoom|true|abc|\nVelocity|true|3\n\nKillAura|true|20|range=3.5;broken;mode=Multi";
            Harness.expect("load(...) updated modules", 1, ModuleState.load(text, modules));
            Harness.expect("KillAura key from the valid line", 20, modules.get(0).key());
            Harness.expect("KillAura range from the valid line", "3.5", modules.get(0).settings().get("range"));
            Harness.expect("KillAura mode", "Multi", modules.get(0).settings().get("mode"));
            Harness.expect("Zoom untouched by its broken line", false, modules.get(2).isEnabled());
            Harness.expect("Velocity untouched by its broken line", false, modules.get(1).isEnabled());
        });
        Harness.finish();
    }
}
