import java.util.ArrayList;
import java.util.List;

public class Check {
    static class TickEvent {}

    static class PacketEvent implements Cancellable {
        final String packet;
        private boolean cancelled;
        PacketEvent(String packet) { this.packet = packet; }
        public boolean isCancelled() { return cancelled; }
        public void cancel() { cancelled = true; }
    }

    static class PacketReceiveEvent extends PacketEvent {
        PacketReceiveEvent(String packet) { super(packet); }
    }

    public static void main(String[] args) {
        Harness.check("delivers by type", () -> {
            EventBus bus = new EventBus();
            List<String> seen = new ArrayList<>();
            bus.subscribe(TickEvent.class, 0, e -> seen.add("tick"));
            bus.subscribe(PacketEvent.class, 0, e -> seen.add("packet " + e.packet));
            bus.subscribe(Object.class, 0, e -> seen.add("any"));
            bus.post(new TickEvent());
            bus.post(new PacketReceiveEvent("velocity"));
            Harness.expect("handlers called", List.of("tick", "any", "packet velocity", "any"), seen);
        });
        Harness.check("priority order", () -> {
            EventBus bus = new EventBus();
            List<String> order = new ArrayList<>();
            bus.subscribe(TickEvent.class, 0, e -> order.add("normal 1"));
            bus.subscribe(TickEvent.class, 100, e -> order.add("high"));
            bus.subscribe(TickEvent.class, 0, e -> order.add("normal 2"));
            bus.subscribe(TickEvent.class, -5, e -> order.add("low"));
            bus.post(new TickEvent());
            Harness.expect("handler order", List.of("high", "normal 1", "normal 2", "low"), order);
        });
        Harness.check("cancellation stops delivery", () -> {
            EventBus bus = new EventBus();
            List<String> order = new ArrayList<>();
            bus.subscribe(PacketEvent.class, 10, e -> { order.add("velocity cancels"); e.cancel(); });
            bus.subscribe(PacketEvent.class, 0, e -> order.add("logger"));
            PacketEvent result = bus.post(new PacketEvent("knockback"));
            Harness.expect("handlers called", List.of("velocity cancels"), order);
            Harness.expect("post(...) returns the cancelled event", true, result.isCancelled());
        });
        Harness.check("unsubscribe", () -> {
            EventBus bus = new EventBus();
            List<String> seen = new ArrayList<>();
            Runnable off = bus.subscribe(TickEvent.class, 0, e -> seen.add("aura"));
            bus.subscribe(TickEvent.class, 0, e -> seen.add("hud"));
            off.run();
            off.run();
            bus.post(new TickEvent());
            Harness.expect("handlers called after unsubscribing aura", List.of("hud"), seen);
        });
        Harness.check("changes during post", () -> {
            EventBus bus = new EventBus();
            List<String> seen = new ArrayList<>();
            Runnable[] offB = new Runnable[1];
            bus.subscribe(TickEvent.class, 10, e -> {
                seen.add("a");
                if (offB[0] != null) { offB[0].run(); offB[0] = null; }
                bus.subscribe(TickEvent.class, 5, x -> seen.add("late"));
            });
            offB[0] = bus.subscribe(TickEvent.class, 0, e -> seen.add("b"));
            bus.post(new TickEvent());
            Harness.expect("first post while a handler changes subscriptions", List.of("a", "b"), seen);
            seen.clear();
            bus.post(new TickEvent());
            Harness.expect("second post sees the changes", List.of("a", "late"), seen.subList(0, 2));
        });
        Harness.finish();
    }
}
