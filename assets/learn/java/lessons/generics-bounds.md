---
title: Bounded type parameters
minutes: 11
exercises: generics-bigger, generics-max
teaches: bounded-generics, comparable, comparable-super
---
Sometimes a generic method needs to *do* something with its values — compare them, add them. A **bound** restricts the type parameter to types that can:

```java
static <T extends Comparable<T>> T max(List<T> items) {
    T best = items.get(0);
    for (T item : items) {
        if (item.compareTo(best) > 0) best = item;
    }
    return best;
}
```

`T extends Comparable<T>` means "any type that can compare itself to its own kind". Now `compareTo` is available on `T`, and `max(List.of(3, 9, 4))` returns `9` as an `Integer`.

### The flexible version
The JDK writes `<T extends Comparable<? super T>>`. The `? super T` accepts types that compare against a supertype — for example a subclass of a class that implements `Comparable` for the parent. Use it in your own utility methods too.

### Multiple bounds
`<T extends Number & Comparable<T>>` requires both. A class bound must come first.

:::tip
`extends` in a bound means "is a subtype of" for both classes and interfaces. There is no `implements` keyword in generics.
:::

:::quiz bounds-why
Without the bound, why doesn't `item.compareTo(best)` compile inside `static <T> T max(List<T> items)`?
- [x] A plain `T` could be any type, so the compiler only allows `Object`'s methods
- [ ] `compareTo` is private
- [ ] Generic methods can't call methods on their parameters
> A bound tells the compiler which methods every possible `T` is guaranteed to have.
:::
