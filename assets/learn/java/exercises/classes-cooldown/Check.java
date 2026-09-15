public class Check {
    public static void main(String[] args) {
        Harness.check("starts ready", () -> Harness.expect("new Cooldown(5).ready()", true, new Cooldown(5).ready()));
        Harness.check("not ready after trigger", () -> {
            Cooldown c = new Cooldown(5);
            c.trigger();
            Harness.expect("ready() right after trigger()", false, c.ready());
        });
        Harness.check("ready after enough ticks", () -> {
            Cooldown c = new Cooldown(3);
            c.trigger();
            c.tick();
            c.tick();
            Harness.expect("ready() after 2 of 3 ticks", false, c.ready());
            c.tick();
            Harness.expect("ready() after 3 of 3 ticks", true, c.ready());
        });
        Harness.check("extra ticks are harmless", () -> {
            Cooldown c = new Cooldown(2);
            for (int i = 0; i < 10; i++) c.tick();
            c.trigger();
            c.tick();
            Harness.expect("ready() one tick after trigger, after idle ticks", false, c.ready());
            c.tick();
            Harness.expect("ready() two ticks after trigger", true, c.ready());
        });
        Harness.finish();
    }
}
