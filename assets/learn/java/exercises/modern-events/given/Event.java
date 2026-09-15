public sealed interface Event permits Event.Tick, Event.KeyPress, Event.ChatMessage {
    record Tick(long tick) implements Event {}

    record KeyPress(int key, boolean down) implements Event {}

    record ChatMessage(String sender, String text) implements Event {}
}
