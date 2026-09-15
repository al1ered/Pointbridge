public class Main {
    static String describe(Event event) {
        return switch (event) {
            case Event.Tick t -> "tick " + t.tick();
            case Event.KeyPress k -> "key " + k.key() + (k.down() ? " down" : " up");
            case Event.ChatMessage m -> "<" + m.sender() + "> " + m.text();
        };
    }
}
