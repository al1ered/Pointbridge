public class Main {
    static String describe(Event event) {
        if (event instanceof Event.Tick(long tick)) return "tick " + tick;
        if (event instanceof Event.KeyPress(int key, boolean down)) return "key " + key + " " + (down ? "down" : "up");
        if (event instanceof Event.ChatMessage(String sender, String text)) return "<" + sender + "> " + text;
        throw new IllegalStateException("unknown event " + event);
    }
}
