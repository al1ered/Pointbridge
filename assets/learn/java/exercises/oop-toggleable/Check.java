public class Check {
    static final class Lamp implements Toggleable {
        boolean lit;
        @Override public boolean isOn() { return lit; }
        @Override public void setOn(boolean on) { lit = on; }
    }

    static void toggle(Toggleable t) {
        try {
            Toggleable.class.getMethod("toggle").invoke(t);
        } catch (NoSuchMethodException e) {
            throw new Harness.Failure("Toggleable has no toggle() method yet");
        } catch (ReflectiveOperationException e) {
            if (e.getCause() instanceof RuntimeException r) throw r;
            throw new RuntimeException(e.getCause());
        }
    }

    public static void main(String[] args) {
        Harness.check("switch stores state", () -> {
            Switch s = new Switch();
            s.setOn(true);
            Harness.expect("isOn() after setOn(true)", true, s.isOn());
            s.setOn(false);
            Harness.expect("isOn() after setOn(false)", false, s.isOn());
            Harness.expect("changes() after two setOn calls", 2, s.changes());
        });
        Harness.check("default toggle", () -> {
            Lamp lamp = new Lamp();
            toggle(lamp);
            Harness.expect("a Lamp's isOn() after toggle()", true, lamp.isOn());
            toggle(lamp);
            Harness.expect("a Lamp's isOn() after two toggles", false, lamp.isOn());
        });
        Harness.check("static factory", () -> {
            Toggleable t = Toggleable.of(true);
            Harness.expectTrue("Toggleable.of(true) should return an object", t != null);
            Harness.expect("Toggleable.of(true).isOn()", true, t.isOn());
            Harness.expect("Toggleable.of(false).isOn()", false, Toggleable.of(false).isOn());
            Harness.expectTrue("Toggleable.of should return a Switch", t instanceof Switch);
        });
        Harness.finish();
    }
}
