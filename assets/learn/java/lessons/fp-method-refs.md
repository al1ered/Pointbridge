---
title: Method references
minutes: 10
exercises: fp-length-ref, fp-refs
teaches: method-refs
---
When a lambda just calls one existing method, a **method reference** says the same thing more directly:

- `s -> s.length()` becomes `String::length`
- `s -> Integer.parseInt(s)` becomes `Integer::parseInt`
- `x -> System.out.println(x)` becomes `System.out::println`
- `() -> new ArrayList<>()` becomes `ArrayList::new`

The four kinds:
- **Static method**: `Integer::parseInt`
- **Instance method of a particular object**: `player::damage`, `System.out::println`
- **Instance method of an arbitrary object** (the first argument becomes the receiver): `String::toUpperCase`
- **Constructor**: `ArrayList::new`

```java
List<Integer> lengths = names.stream().map(String::length).toList();
names.forEach(System.out::println);
Map<String, List<Kill>> byPlayer = new HashMap<>();
byPlayer.computeIfAbsent(player, k -> new ArrayList<>());   // a lambda: ArrayList::new would take k as capacity
```

Use whichever reads better. A method reference is great when the name says it all; a lambda is clearer when there's any logic or when argument order would surprise the reader.

:::quiz methodref-kind
In `names.stream().map(String::toUpperCase)`, which object's `toUpperCase` is called?
- [ ] A new empty `String`
- [x] Each element of the stream, one at a time
- [ ] The class `String` itself, statically
> `String::toUpperCase` is "an instance method of an arbitrary object": the function's argument becomes the receiver.
:::
