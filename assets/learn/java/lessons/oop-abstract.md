---
title: Abstract classes and template methods
minutes: 13
exercises: oop-every-second, oop-module
teaches: inheritance
---
An **abstract class** is a partial class: it can hold fields and finished methods, and leave some methods `abstract` for subclasses to fill in. You can't `new` it directly.

The classic use is the **template method**: the base class fixes the order of steps, and subclasses supply the steps.

```java
public abstract class Module {
    private boolean enabled;

    public final void toggle() {         // final: subclasses can't break the sequence
        enabled = !enabled;
        if (enabled) onEnable(); else onDisable();
    }

    public boolean isEnabled() { return enabled; }

    protected abstract void onEnable();
    protected void onDisable() {}         // optional hook with an empty default
}
```

A subclass only writes what's special about it:

```java
public class Sprint extends Module {
    @Override
    protected void onEnable() { player.setSprinting(true); }
}
```

### Interface or abstract class?
Use an **interface** for a capability many unrelated classes can have (`Comparable`, `Renderable`). Use an **abstract class** when subclasses share state and a fixed workflow. A class can implement many interfaces but extend only one class.

### super
`super.method()` calls the parent's version from an override, and `super(...)` calls the parent constructor — it must be the first statement, and if you don't write it Java inserts `super()`.

:::quiz oop-final-template
Why is `toggle()` declared `final` in the base `Module`?
- [ ] Final methods run faster
- [x] So no subclass can skip or reorder the enable/disable bookkeeping
- [ ] Abstract classes require it
> Subclasses customise the hooks, while the base class guarantees the state and the hook calls always happen together.
:::
