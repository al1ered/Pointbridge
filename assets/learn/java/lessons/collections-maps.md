---
title: Maps: counting, grouping and defaults
minutes: 14
exercises: collections-count-words, collections-kills
teaches: maps
---
A `Map<K, V>` stores one value per key. `HashMap` is the default; `LinkedHashMap` keeps insertion order; `TreeMap` keeps keys sorted.

### The methods that save you code

```java
counts.getOrDefault(name, 0);                 // no null check
counts.merge(name, 1, Integer::sum);          // add 1, starting from 1
byTeam.computeIfAbsent(team, k -> new ArrayList<>()).add(player);   // group
cache.putIfAbsent(key, value);
map.forEach((k, v) -> ...);
```

Counting with `merge` replaces the usual get / null-check / put dance:

```java
Map<String, Integer> kills = new HashMap<>();
for (String killer : killers) kills.merge(killer, 1, Integer::sum);
```

### Iterating
`map.entrySet()` gives key and value together — use it instead of looping over `keySet()` and calling `get` for each key.

```java
for (Map.Entry<String, Integer> e : kills.entrySet()) {
    System.out.println(e.getKey() + ": " + e.getValue());
}
```

### Keys must behave
A key's `equals`/`hashCode` must not change while it's in the map. Mutable objects used as keys and then modified become unreachable. Strings, enums and records make good keys.

:::quiz maps-merge
After `m.merge("a", 1, Integer::sum)` runs three times on an empty `HashMap<String, Integer>`, what is `m.get("a")`?
- [ ] 1
- [x] 3
- [ ] null
> The first call inserts 1; each later call combines the old value with 1 using `Integer::sum`.
:::
