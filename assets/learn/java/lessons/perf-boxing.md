---
title: Boxing and primitive collections
minutes: 13
exercises: perf-primitive-sum, perf-intlist
teaches: boxing
---
Generics need objects, so `List<Integer>` stores **boxed** `Integer` objects. Each box is an object with a header — around 16 bytes to hold 4 bytes of data — plus a reference in the list, and summing means chasing pointers all over memory.

```java
List<Integer> ids = new ArrayList<>();
for (int i = 0; i < 1_000_000; i++) ids.add(i);   // up to a million Integer objects
```

`Integer.valueOf` caches `-128..127`, so small values don't allocate — which makes boxing costs look fine in tests with small numbers and then show up in real data.

### Avoiding boxing
- Use `int[]`, `long[]`, `double[]` when the size is known or bounded.
- Use a small **growable primitive list** (an `int[]` plus a size, doubling when full) when it isn't — the same idea as `ArrayList`, minus the boxes.
- Use `IntStream`/`mapToInt` instead of `Stream<Integer>`.
- Watch `Map<K, Integer>` counters in hot paths; a `long[]` indexed by an enum ordinal, or an `EnumMap` of mutable counters, avoids reboxing on every update.
- Libraries like fastutil (which Minecraft ships) provide `IntArrayList`, `Int2ObjectMap` and friends.

:::modding
Minecraft already bundles fastutil, so in a mod you can use `it.unimi.dsi.fastutil.ints.IntArrayList` for free when you need a primitive list in a hot path.
:::

:::quiz boxing-cache
Why might a benchmark with `List<Integer>` of values `0..100` hide the boxing cost?
- [ ] Lists of small values are stored as arrays
- [x] `Integer.valueOf` returns cached objects for -128..127, so no new boxes are created
- [ ] The JIT removes boxing for small lists
> The cache means small values reuse shared `Integer` objects. Real IDs, ticks and coordinates are usually outside that range.
:::
