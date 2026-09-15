---
title: Records
minutes: 13
exercises: modern-pos-north, modern-target
teaches: records
---
A `record` is a class whose job is to carry data. One line gives you private final fields, a constructor, accessors, `equals`, `hashCode` and `toString`:

```java
record Target(String name, double health, double distance) {}

Target t = new Target("Steve", 20, 3.5);
t.name();        // accessors have no "get"
t.toString();    // Target[name=Steve, health=20.0, distance=3.5]
```

### Compact constructors validate
Add rules without repeating the field list. The parameters are assigned to the fields automatically at the end:

```java
record Target(String name, double health, double distance) {
    Target {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("name is required");
        if (health < 0) throw new IllegalArgumentException("health can't be negative: " + health);
    }
}
```

### Records can have methods
Add derived values and "withers" that return a modified copy — records are immutable, so a change means a new record:

```java
boolean inRange(double range) { return distance <= range; }
Target withHealth(double h) { return new Target(name, h, distance); }
```

### What records can't do
They can't extend another class (they already extend `Record`), their fields are always final, and they're shallowly immutable: a record holding a `List` should copy it in the compact constructor.

:::tip
Use records for values: positions, events, results, config entries. Use a normal class when the object has an identity and changes over time (a module, a connection).
:::

:::quiz record-equals
`new Target("A", 5, 1).equals(new Target("A", 5, 1))` for a record — what's the result?
- [x] `true`
- [ ] `false`, they're different objects
- [ ] It doesn't compile without overriding `equals`
> Records generate `equals` that compares every component.
:::
