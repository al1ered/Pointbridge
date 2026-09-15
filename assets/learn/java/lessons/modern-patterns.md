---
title: Pattern matching: instanceof, switch and records
minutes: 14
exercises: modern-text-length, modern-shapes, modern-describe
teaches: pattern-guards, record-patterns, unknown-wildcard
---
Pattern matching removes the "check type, then cast" boilerplate.

### instanceof with a binding

```java
if (obj instanceof String s && !s.isBlank()) {
    System.out.println(s.length());   // s is already a String
}
```

### Switch patterns and guards
A `switch` can match on types, with `when` guards for extra conditions. Cases are checked in order, so put the more specific ones first. `case null` handles null instead of throwing.

```java
static String describe(Object o) {
    return switch (o) {
        case null -> "nothing";
        case Integer n when n < 0 -> "negative " + n;
        case Integer n -> "number " + n;
        case String s -> "text of " + s.length();
        case List<?> list -> "list of " + list.size();
        default -> "something else";
    };
}
```

`List<?>` means "a list of some element type I don't know": you can still ask for its `size()`, but because of how generics work (unit 5) a pattern can't check `List<String>` at runtime.

### Record patterns
Deconstruct a record right in the pattern — and nest patterns:

```java
double area = switch (shape) {
    case Circle(double r) -> Math.PI * r * r;
    case Rect(double w, double h) -> w * h;
};
```

:::modding
Packet handlers are a natural fit: `switch (packet) { case EntityVelocityS2CPacket p when p.getEntityId() == player.getId() -> ... }` reads much better than a chain of `instanceof` checks and casts.
:::

:::quiz pattern-order
Why must `case Integer n when n < 0` come before `case Integer n`?
- [x] Cases are tried in order, and the unguarded case would match every Integer first
- [ ] Guards have to be at the top of a switch
- [ ] It doesn't matter
> The compiler even reports the guarded case as unreachable ("dominated") if it comes after the unguarded one.
:::
