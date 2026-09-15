import java.util.ArrayList;
import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("bind and look up", () -> {
            Keybinds k = new Keybinds();
            k.bind(Action.ZOOM, 67);
            Harness.expect("keyFor(ZOOM)", 67, k.keyFor(Action.ZOOM));
            Harness.expect("actionFor(67)", Action.ZOOM, k.actionFor(67));
            Harness.expect("keyFor(PANIC) unbound", -1, k.keyFor(Action.PANIC));
            Harness.expect("actionFor(1) unbound", null, k.actionFor(1));
        });
        Harness.check("one action per key", () -> {
            Keybinds k = new Keybinds();
            k.bind(Action.ZOOM, 67);
            k.bind(Action.FREECAM, 67);
            Harness.expect("actionFor(67) after moving it", Action.FREECAM, k.actionFor(67));
            Harness.expect("keyFor(ZOOM) after its key moved", -1, k.keyFor(Action.ZOOM));
        });
        Harness.check("unbind", () -> {
            Keybinds k = new Keybinds();
            k.bind(Action.PANIC, 80);
            k.unbind(Action.PANIC);
            Harness.expect("keyFor(PANIC) after unbind", -1, k.keyFor(Action.PANIC));
            Harness.expect("actionFor(80) after unbind", null, k.actionFor(80));
        });
        Harness.check("declaration order", () -> {
            Keybinds k = new Keybinds();
            k.bind(Action.PANIC, 1);
            k.bind(Action.TOGGLE_GUI, 2);
            k.bind(Action.FREECAM, 3);
            Harness.expect("the order of all().keySet()", List.of(Action.TOGGLE_GUI, Action.FREECAM, Action.PANIC), new ArrayList<>(k.all().keySet()));
        });
        Harness.finish();
    }
}
