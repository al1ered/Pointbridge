---
title: Default methods and static interface methods
minutes: 11
exercises: oop-shout, oop-toggleable
teaches: default-methods
---
Since Java 8 an interface can contain **default methods** (with a body) and **static methods**. Defaults let an interface give every implementation a behaviour for free, built on the abstract methods.

```java
public interface Toggleable {
    boolean isOn();
    void setOn(boolean on);

    default void toggle() {           // every implementation gets this
        setOn(!isOn());
    }

    static Toggleable startingOn() {  // a factory on the interface itself
        Switch s = new Switch();
        s.setOn(true);
        return s;
    }
}
```

An implementation can still override a default when it can do better.

### Defaults can't have state
Interfaces have no instance fields, so a default method can only work through the other methods. That's a good constraint: it keeps defaults simple and predictable.

### The diamond
If a class implements two interfaces with the same default method, the compiler makes you override it and pick — for example with `A.super.describe()`.

:::tip
`List.sort`, `Map.getOrDefault` and `Iterable.forEach` are all default methods: the JDK added them to old interfaces without breaking every existing implementation.
:::

:::quiz oop-default-state
What can a default method in an interface use?
- [ ] Instance fields declared in the interface
- [x] The interface's other methods (and its parameters)
- [ ] Private fields of the implementing class
> Interfaces have no instance fields. A default builds on the abstract methods every implementation must provide.
:::
