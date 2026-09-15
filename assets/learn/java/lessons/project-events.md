---
title: Capstone 3: an event bus
minutes: 14
exercises: project-signal, project-event-bus
---
Modules react to things happening: a tick, a packet, a key press, rendering. Instead of every system calling every module directly, they **post events** to an **event bus**, and modules **subscribe** to the events they care about.

```java
bus.subscribe(TickEvent.class, 0, event -> aura.onTick());
bus.subscribe(PacketEvent.class, 100, event -> {
    if (event.packet() instanceof VelocityPacket) event.cancel();   // high priority runs first
});

PacketEvent result = bus.post(new PacketEvent(packet));
if (!result.isCancelled()) handle(packet);
```

### The rules that make a bus predictable
- **Priority**: higher priority handlers run first; equal priority runs in subscription order.
- **Type hierarchy**: a handler for `PacketEvent` also receives subclasses like `PacketReceiveEvent`; a handler for `Object` receives everything.
- **Cancellation**: an event implementing `Cancellable` stops going to further handlers once cancelled — that's how Velocity "eats" a knockback packet before other modules see it.
- **Snapshot on post**: subscribing or unsubscribing inside a handler takes effect from the *next* post. Changing the list you're iterating is a `ConcurrentModificationException` waiting to happen.
- **Unsubscribing**: return a handle (a `Runnable`) from `subscribe`; modules call it when they're disabled.

### Generics for type safety
`<E> Runnable subscribe(Class<E> type, int priority, Consumer<? super E> handler)` lets `bus.subscribe(TickEvent.class, 0, e -> e.tick())` compile with `e` typed as `TickEvent` — the class token drives the type (erasure again).

### Helpers for the bus
- `type.isInstance(event)` is `instanceof` for a `Class` object you only have at runtime.
- A handler is a `Consumer<T>`; run it with `handler.accept(event)`.
- Order listeners with `Comparator.comparingInt(Listener::priority).thenComparingLong(Listener::order)` — priority first, then registration order.

:::modding
Priority plus cancellation is exactly how conflicting modules are resolved in a client: an anti-knockback handler at high priority cancels the packet event before a logger at low priority would ever record it.
:::

:::quiz bus-snapshot
A handler subscribes a new handler during `post`. Should the new handler receive the event currently being posted?
- [ ] Yes, immediately
- [x] No: changes apply from the next post, since post works on a snapshot of the handlers
- [ ] Only if it has higher priority
> Snapshotting makes a post's behaviour independent of what handlers do to the subscription list, and avoids modifying a list while iterating it.
:::
