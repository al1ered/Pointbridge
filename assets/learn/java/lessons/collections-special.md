---
title: EnumMap, EnumSet, ArrayDeque and PriorityQueue
minutes: 13
exercises: collections-last-three, collections-fps, collections-keybinds
teaches: special-collections
---
Beyond the big three, a few collections are the right tool often enough to know by heart.

### EnumMap and EnumSet
When keys are enum constants, `EnumMap` stores values in an array indexed by ordinal: faster than `HashMap`, iterates in declaration order, and never boxes. `EnumSet` is a bit set.

```java
Map<Action, Integer> binds = new EnumMap<>(Action.class);
Set<Category> shown = EnumSet.of(Category.COMBAT, Category.RENDER);
```

### ArrayDeque: queues, stacks and sliding windows
`ArrayDeque` does `addLast`/`pollFirst` (a queue) and `push`/`pop` (a stack) in constant time. It's the best choice for a **sliding window**: add new samples at the back and drop old ones from the front.

```java
Deque<Double> window = new ArrayDeque<>();
window.addLast(sample);
if (window.size() > 20) window.pollFirst();
```

It doesn't accept `null`.

### PriorityQueue
Always hands you the smallest element first (by natural order or a comparator). Great for "next scheduled task" or "closest node" in pathfinding — note that iterating it is *not* in sorted order; only `poll` is.

### Read-only views
`Collections.unmodifiableMap(map)` wraps a map so callers can read it but not change it (`put` throws). Unlike `Map.copyOf`, it's a *view*: your own later changes to the map still show through, which is exactly what you want for a registry you keep updating.

:::modding
An FPS or CPS counter is a sliding window over recent frame times; pathfinding (A*) keeps its open set in a `PriorityQueue` ordered by estimated cost.
:::

:::quiz pq-iterate
You add 5, 1, 3 to a `PriorityQueue<Integer>` and loop over it with for-each. What's guaranteed?
- [ ] It prints 1, 3, 5
- [x] Only that `poll()` would return 1 first; iteration order isn't sorted
- [ ] It prints 5, 1, 3
> A priority queue is a heap. Only `peek`/`poll` respect the order.
:::
