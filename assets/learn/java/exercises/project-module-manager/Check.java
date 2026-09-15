import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class Check {
    static ModuleManager sample(List<Module> out) {
        ModuleManager mm = new ModuleManager();
        for (String[] m : new String[][]{{"KillAura", "Combat"}, {"zoom", "Render"}, {"ESP", "Render"}, {"Velocity", "Combat"}, {"AutoTool", "Player"}}) {
            Module module = new Module(m[0], m[1]);
            out.add(module);
            mm.register(module);
        }
        return mm;
    }

    public static void main(String[] args) {
        Harness.check("register and find", () -> {
            List<Module> modules = new ArrayList<>();
            ModuleManager mm = sample(modules);
            Harness.expect("find(\" killaura \")", Optional.of(modules.get(0)), mm.find(" killaura "));
            Harness.expect("find(\"ZOOM\")", Optional.of(modules.get(1)), mm.find("ZOOM"));
            Harness.expect("find(\"fly\")", Optional.empty(), mm.find("fly"));
        });
        Harness.check("duplicates rejected", () -> {
            ModuleManager mm = sample(new ArrayList<>());
            Harness.expectThrows("register(new Module(\"esp\", ...))", IllegalArgumentException.class, () -> mm.register(new Module("esp", "Render")));
        });
        Harness.check("toggle by name", () -> {
            List<Module> modules = new ArrayList<>();
            ModuleManager mm = sample(modules);
            Harness.expect("toggle(\"velocity\")", true, mm.toggle("velocity"));
            Harness.expect("the module's isEnabled()", true, modules.get(3).isEnabled());
            Harness.expect("toggle(\"Velocity\") again", false, mm.toggle("Velocity"));
            Harness.expectThrows("toggle(\"fly\")", IllegalArgumentException.class, () -> mm.toggle("fly"));
        });
        Harness.check("keybinds", () -> {
            List<Module> modules = new ArrayList<>();
            ModuleManager mm = sample(modules);
            modules.get(0).setKey(82);
            modules.get(3).setKey(82);
            Harness.expect("onKey(82) with two modules bound", 2, mm.onKey(82));
            Harness.expect("KillAura enabled after onKey(82)", true, modules.get(0).isEnabled());
            Harness.expect("onKey(-1)", 0, mm.onKey(-1));
            Harness.expect("onKey(10) with nothing bound", 0, mm.onKey(10));
        });
        Harness.check("enabled list", () -> {
            List<Module> modules = new ArrayList<>();
            ModuleManager mm = sample(modules);
            mm.toggle("Velocity");
            mm.toggle("zoom");
            mm.toggle("AutoTool");
            Harness.expect("enabled()", List.of(modules.get(4), modules.get(3), modules.get(1)), mm.enabled());
        });
        Harness.check("by category", () -> {
            ModuleManager mm = sample(new ArrayList<>());
            Map<String, List<String>> groups = mm.byCategory();
            Harness.expect("byCategory()", Map.of("Combat", List.of("KillAura", "Velocity"), "Player", List.of("AutoTool"), "Render", List.of("ESP", "zoom")), groups);
            Harness.expect("category order", List.of("Combat", "Player", "Render"), new ArrayList<>(groups.keySet()));
        });
        Harness.finish();
    }
}
