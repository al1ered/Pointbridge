---
title: Wildcards and PECS
minutes: 14
exercises: generics-count-positive, generics-pecs
teaches: wildcards
---
`List<Integer>` is **not** a `List<Number>`, even though `Integer` is a `Number`. If it were, you could add a `Double` to a list of integers through the `List<Number>` reference. Wildcards give you the flexibility safely.

### `? extends T` — read from it
`List<? extends Number>` is "a list of some subtype of `Number`". You can **read** `Number`s out of it, but you can't add anything (the compiler doesn't know which subtype it really holds).

```java
static double sum(Collection<? extends Number> numbers) {
    double total = 0;
    for (Number n : numbers) total += n.doubleValue();
    return total;
}
sum(List.of(1, 2, 3));        // List<Integer> works
sum(List.of(1.5, 2.5));       // List<Double> works
```

### `? super T` — write into it
`List<? super Integer>` is "a list that can hold `Integer`s" — maybe a `List<Number>` or `List<Object>`. You can **add** `Integer`s; reading only gives you `Object`.

### PECS
**P**roducer **E**xtends, **C**onsumer **S**uper. A parameter you read values *from* is a producer: `? extends T`. A parameter you put values *into* is a consumer: `? super T`.

```java
static <T> void copyInto(List<? super T> target, List<? extends T> source) {
    for (T item : source) target.add(item);
}
```

`Collections.copy` and `Comparator<? super T>` in sorting follow exactly this rule.

:::quiz pecs
You write `void addDefaults(List<??> list)` which adds `Integer` values into `list`. Which wildcard lets callers pass a `List<Integer>`, a `List<Number>` or a `List<Object>`?
- [ ] `List<? extends Integer>`
- [x] `List<? super Integer>`
- [ ] `List<Integer>`
> The list consumes Integers, so it's `? super Integer`. `? extends` would forbid adding at all, and `List<Integer>` would reject `List<Number>`.
:::
