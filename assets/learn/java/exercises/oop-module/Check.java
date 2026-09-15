import java.util.ArrayList;
import java.util.List;

public class Check {
    static final class Probe extends Module {
        final List<String> calls = new ArrayList<>();
        Probe() { super("Probe"); }
        @Override protected void onEnable() { calls.add("enable:" + isEnabled()); }
        @Override protected void onDisable() { calls.add("disable:" + isEnabled()); }
    }

    public static void main(String[] args) {
        Harness.check("starts disabled", () -> {
            Probe p = new Probe();
            Harness.expect("isEnabled() on a new module", false, p.isEnabled());
            Harness.expect("name()", "Probe", p.name());
        });
        Harness.check("toggle flips the state", () -> {
            Probe p = new Probe();
            p.toggle();
            Harness.expect("isEnabled() after one toggle", true, p.isEnabled());
            p.toggle();
            Harness.expect("isEnabled() after two toggles", false, p.isEnabled());
        });
        Harness.check("hooks run in order", () -> {
            Probe p = new Probe();
            p.toggle();
            p.toggle();
            p.toggle();
            Harness.expect("hook calls (with isEnabled() inside each hook)", List.of("enable:true", "disable:false", "enable:true"), p.calls);
        });
        Harness.check("sprint counts enables", () -> {
            Sprint s = new Sprint();
            Harness.expect("new Sprint().name()", "Sprint", s.name());
            for (int i = 0; i < 5; i++) s.toggle();
            Harness.expect("enables() after 5 toggles", 3, s.enables());
        });
        Harness.finish();
    }
}
