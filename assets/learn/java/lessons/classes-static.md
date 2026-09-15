---
title: static members, constants and factories
minutes: 11
exercises: classes-entity-ids, classes-color
teaches: hex-and-bits, static-fields, try-catch-basics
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

### Hex and bits
A colour packs red, green and blue into one `int`. `0xFF` is 255 written in hex (`0x` means hexadecimal), `<<` shifts bits left, `|` combines the parts, and `>>` with `& 0xFF` takes a part back out:

```java
int packed = (r << 16) | (g << 8) | b;
int red = (packed >> 16) & 0xFF;
int parsed = Integer.parseInt("FF8800", 16);   // hex text to int
String hex = "%02X".formatted(255);             // "FF": two hex digits
```

Parsing can fail: `Integer.parseInt` throws `NumberFormatException` when the text isn't a number. Catch it to turn it into your own error message (unit 8 covers exceptions properly):

```java
try {
    int value = Integer.parseInt(text, 16);
} catch (NumberFormatException e) {
    throw new IllegalArgumentException("not hex: " + text, e);
}
```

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
