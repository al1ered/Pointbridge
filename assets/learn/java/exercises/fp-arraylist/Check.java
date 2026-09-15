import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("only enabled modules", () -> Harness.expectText("arraylist([Zoom on, ESP off])", "Zoom", Main.arraylist(List.of(new ModuleInfo("Zoom", true), new ModuleInfo("ESP", false)))));
        Harness.check("longest first", () -> Harness.expectText("arraylist([ESP, KillAura, Zoom])", "KillAura\nZoom\nESP", Main.arraylist(List.of(new ModuleInfo("ESP", true), new ModuleInfo("KillAura", true), new ModuleInfo("Zoom", true)))));
        Harness.check("ties alphabetical", () -> Harness.expectText("arraylist([Velocity, AutoTool, Criticals])", "Criticals\nAutoTool\nVelocity", Main.arraylist(List.of(new ModuleInfo("Velocity", true), new ModuleInfo("AutoTool", true), new ModuleInfo("Criticals", true)))));
        Harness.check("empty", () -> Harness.expect("arraylist([FreeCam off])", "", Main.arraylist(List.of(new ModuleInfo("FreeCam", false))).strip()));
        Harness.finish();
    }
}
