---
title: static members, constants and factories
minutes: 8
exercises: classes-color
---
`static` means "belongs to the class, not to any one object". There's exactly one copy of a static field, shared by everyone.

- **Constants**: `static final int MAX_STACK = 64;` — named in UPPER_SNAKE_CASE.
- **Utility methods** that don't need an object: `Math.max`, `Integer.parseInt`.
- **Static factory methods**: named constructors like `Color.rgb(255, 0, 0)` or `List.of(...)`.

### Why factories?
A constructor always creates a new object of exactly that class and can't have a descriptive name. A factory method can validate input with a clear name, return a cached instance, or parse a different representation.

```java
public final class Color {
    static final Color WHITE = new Color(0xFFFFFF);
    private final int rgb;

    private Color(int rgb) { this.rgb = rgb; }        // only factories create colours

    static Color rgb(int r, int g, int b) {
        check(r); check(g); check(b);
        return new Color((r << 16) | (g << 8) | b);
    }
}
```

A `private` constructor forces everyone through the factories, so every `Color` in the program was validated.

### Static state is global state
A mutable `static` field is shared by the whole program — every thread, every module. Use it sparingly: it's hard to test and hard to reset.

:::modding
Registries in mods are static: `Registries.ITEM` holds every item for the whole game. That's fine for things created once at startup, and a trap for per-world or per-player data that must reset when you leave a server.
:::

:::quiz static-shared
A class has `static int created;` and its constructor does `created++`. After `new A(); new A(); new A();`, what is `A.created`?
- [ ] 1 for each object
- [x] 3
- [ ] 0
> There's one shared `created` field for the class, and every constructor call increments it.
:::
