---
title: Streams and collectors
minutes: 15
exercises: fp-upper-names, fp-kill-stats, fp-arraylist, fp-tags
teaches: streams
---
A **stream** is a pipeline over a sequence of values: a source, some intermediate steps, and one terminal operation that produces a result.

```java
double avgHit = hits.stream()                 // source
        .filter(h -> h.target().isPlayer())   // intermediate
        .mapToDouble(Hit::damage)             // intermediate (to a DoubleStream)
        .average()                            // terminal
        .orElse(0);
```

Nothing happens until the terminal operation runs, and a stream can only be used once.

### Common steps
- `filter`, `map`, `flatMap` (one element to many), `distinct`, `sorted`, `limit`, `skip`
- `mapToInt`/`mapToDouble` for number streams with `sum`, `average`, `max`
- terminals: `toList()`, `count()`, `anyMatch`, `allMatch`, `findFirst`, `min`/`max` with a comparator, `reduce`

### Collectors
`collect` builds richer results:

```java
Map<String, Long> killsPerWeapon = kills.stream()
        .collect(Collectors.groupingBy(Kill::weapon, Collectors.counting()));

String line = names.stream().collect(Collectors.joining(", ", "[", "]"));
```

`groupingBy` with a downstream collector (`counting`, `mapping`, `summingInt`, `toSet`) handles most "group and aggregate" jobs in one expression.

### flatMap
When each element holds a collection, `flatMap` streams all of their contents:

```java
List<String> allTags = waypoints.stream().flatMap(w -> w.tags().stream()).distinct().toList();
```

:::tip
Streams shine for data transformations that read top to bottom. If you find yourself writing side effects inside `map` or `forEach` to update outside state, a loop is usually clearer.
:::

:::quiz stream-lazy
`list.stream().filter(x -> { System.out.println(x); return true; });` — what does it print?
- [ ] Every element
- [x] Nothing: there's no terminal operation
- [ ] Only the first element
> Intermediate operations are lazy. Without `toList()`, `count()` or another terminal, the pipeline never runs.
:::
