public class Check {
    public static void main(String[] args) {
        Harness.check("ticks", () -> Harness.expect("describe(new Tick(42))", "tick 42", Main.describe(new Event.Tick(42))));
        Harness.check("keys", () -> {
            Harness.expect("describe(new KeyPress(65, true))", "key 65 down", Main.describe(new Event.KeyPress(65, true)));
            Harness.expect("describe(new KeyPress(32, false))", "key 32 up", Main.describe(new Event.KeyPress(32, false)));
        });
        Harness.check("chat", () -> Harness.expect("describe(new ChatMessage(\"Steve\", \"hello\"))", "<Steve> hello", Main.describe(new Event.ChatMessage("Steve", "hello"))));
        Harness.finish();
    }
}
