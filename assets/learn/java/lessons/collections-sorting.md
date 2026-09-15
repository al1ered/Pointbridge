---
title: Comparable and Comparator
minutes: 13
exercises: collections-by-length, collections-sort-targets
teaches: comparators
---
Sorting needs an order. A class can define its **natural order** by implementing `Comparable<T>`, or you can pass a **Comparator** that defines any order you like.

### compareTo returns a sign
`a.compareTo(b)` returns a negative number if `a` comes first, zero if equal, positive if `b` comes first. Never compute it by subtraction (`a - b` overflows); use `Integer.compare(a, b)` or `Double.compare(a, b)`.

### Building comparators

```java
Comparator<Target> order = Comparator
        .comparingDouble(Target::distance)          // nearest first
        .thenComparingDouble(Target::health)        // then weakest
        .thenComparing(Target::name);               // then by name

List<Target> sorted = new ArrayList<>(targets);
sorted.sort(order);
```

- `Comparator.comparing(Target::name)`, `Comparator.comparingInt` and `Comparator.comparingDouble` build an order from a key; `thenComparing`, `thenComparingInt`, `thenComparingLong` and `thenComparingDouble` break ties.
- `Comparator.naturalOrder()` uses the elements' own `compareTo` (numbers ascending, text alphabetically).
- `.reversed()` flips an order: `comparing(Target::health).reversed()` puts the healthiest first.
- `Comparator.nullsLast(...)` handles null values.
- `comparingInt`/`comparingDouble` avoid boxing.

### Sort a copy unless you own the list
`list.sort` changes the list in place. If the caller gave you the list, copy it first or they'll see it reordered.

:::modding
KillAura target selection is usually exactly this: a comparator chain over distance, health and angle, applied to a copy of the candidate list each tick.
:::

:::quiz sort-subtract
Why is `return a.health - b.health;` a risky `compareTo` for `int` health?
- [ ] It sorts backwards
- [x] The subtraction can overflow and give the wrong sign
- [ ] Subtraction isn't allowed in comparators
> With large or negative values, `a - b` wraps around. `Integer.compare(a, b)` never overflows.
:::
