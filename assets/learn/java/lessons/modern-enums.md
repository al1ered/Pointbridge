---
title: Enums with fields and behaviour
minutes: 13
exercises: modern-tier-damage, modern-category, modern-direction
teaches: enums
---
An `enum` is a class with a fixed set of instances. It's far safer than string or int constants: the compiler knows every possible value, `switch` can check you covered them all, and you can't pass a typo.

```java
public enum Category {
    COMBAT("Combat"), MOVEMENT("Movement"), RENDER("Render"), PLAYER("Player"), MISC("Misc");

    private final String displayName;

    Category(String displayName) {        // enum constructors are always private
        this.displayName = displayName;
    }

    public String displayName() { return displayName; }
}
```

### What every enum gets
- `Category.values()` — all constants, in declaration order.
- `Category.valueOf("RENDER")` — by exact name; throws `IllegalArgumentException` for anything else.
- `name()` and `ordinal()` (the position). Don't store ordinals in config files: reordering the constants silently changes what they mean.
- Enums can be compared with `==`, used in `switch`, and are perfect keys for `EnumMap`.

### Behaviour per constant
Methods can use the constant's fields, so logic lives with the data:

```java
public enum Direction {
    NORTH(0, -1), EAST(1, 0), SOUTH(0, 1), WEST(-1, 0);
    final int dx, dz;
    Direction(int dx, int dz) { this.dx = dx; this.dz = dz; }

    Direction clockwise() { return values()[(ordinal() + 1) % 4]; }
}
```

:::modding
Save modules' categories and modes by `name()`, never by `ordinal()`. Adding a new mode in the middle of an enum would otherwise flip every saved config to the wrong mode.
:::

:::quiz enum-valueof
What does `Category.valueOf("combat")` do for the enum above?
- [ ] Returns `COMBAT`
- [x] Throws `IllegalArgumentException`
- [ ] Returns `null`
> `valueOf` matches the exact constant name. For case-insensitive lookup, loop over `values()` and compare with `equalsIgnoreCase`.
:::
