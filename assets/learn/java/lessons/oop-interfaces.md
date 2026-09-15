---
title: Interfaces and polymorphism
minutes: 13
exercises: oop-bow, oop-shapes, oop-damage
teaches: interfaces
---
An **interface** is a contract: a list of methods a type promises to have. Code written against the interface works with every class that implements it — that's **polymorphism**.

```java
interface DamageSource {
    double damageAgainst(double armor);
}

class Melee implements DamageSource {
    private final double base;
    Melee(double base) { this.base = base; }

    @Override
    public double damageAgainst(double armor) {
        return Math.max(0, base - armor * 0.5);
    }
}
```

Now `double total(List<DamageSource> hits, double armor)` doesn't care whether a hit is melee, magic or a projectile. Adding a new kind of damage doesn't touch that code.

### Program to the interface
Declare variables and parameters with the most general type that has what you need: `List<String> names = new ArrayList<>();`. Then swapping the implementation is a one-word change.

### @Override
Always write `@Override` on methods that implement or override something. If you misspell the name or get a parameter type wrong, the compiler tells you instead of silently adding a new, unused method.

:::modding
Fabric is built on this idea: `ClientTickEvents.END_CLIENT_TICK.register(client -> ...)` accepts anything implementing the event's interface, and a lambda is the shortest way to write one.
:::

:::quiz oop-program-to
Why declare `List<String> names = new ArrayList<>();` instead of `ArrayList<String> names = ...`?
- [x] Code using `names` only relies on the `List` contract, so the implementation can change freely
- [ ] `ArrayList` variables are slower
- [ ] Generics only work with interfaces
> The variable's type decides what the rest of the code may use. The narrower that promise, the easier it is to change what's behind it.
:::
