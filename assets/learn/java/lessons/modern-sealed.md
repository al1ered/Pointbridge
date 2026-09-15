---
title: Sealed interfaces
minutes: 13
exercises: modern-hit-damage, modern-events
teaches: sealed-types, switch-patterns
---
A `sealed` interface lists exactly which types may implement it. That turns "some kind of event" into a **closed set** the compiler knows about.

```java
sealed interface Event permits Tick, KeyPress, ChatMessage {}

record Tick(long tick) implements Event {}
record KeyPress(int key, boolean down) implements Event {}
record ChatMessage(String sender, String text) implements Event {}
```

Nobody can add a fourth kind elsewhere. In exchange, a `switch` over an `Event` can be **exhaustive** without a `default` — and if you add a new permitted type later, every switch that forgot it stops compiling. That's the compiler finding your bugs.

```java
static String describe(Event e) {
    return switch (e) {
        case Tick t -> "tick " + t.tick();
        case KeyPress k -> "key " + k.key() + (k.down() ? " down" : " up");
        case ChatMessage m -> "<" + m.sender() + "> " + m.text();
    };
}
```

`case Tick t ->` matches when `e` is a `Tick` and gives you it as the variable `t`, already typed as `Tick`, so `t.tick()` works without a cast. The next lesson adds guards and patterns that take records apart.

### Sealed vs enum
An enum is a fixed set of *values*; a sealed hierarchy is a fixed set of *types*, each carrying its own data. Records plus sealed interfaces are Java's version of what other languages call algebraic data types.

:::quiz sealed-exhaustive
You add `record MouseClick(int button) implements Event` to the permits list. What happens to the `describe` switch above?
- [ ] It returns null for clicks
- [x] It stops compiling until you handle `MouseClick`
- [ ] It throws at runtime
> A switch without `default` over a sealed type must cover every permitted type. The compiler reports the missing case.
:::
