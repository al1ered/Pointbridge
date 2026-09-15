---
title: When not to use streams
minutes: 13
exercises: fp-count-alive, fp-no-alloc
---
Streams are expressive, but they aren't free. Every pipeline creates objects — the stream stages, often a lambda, an `Optional`, and boxed numbers when you use `Stream<Integer>` instead of `IntStream`. For a list processed once when a menu opens, that doesn't matter. For code that runs **every frame or every tick**, it's garbage the collector has to clean up, and GC pauses show up as stutter.

```java
// Runs 144 times a second in a render hook: allocates every frame.
Entity nearest = world.entities().stream()
        .filter(e -> e != player)
        .min(Comparator.comparingDouble(e -> e.squaredDistanceTo(player)))
        .orElse(null);

// Same result, no allocation.
Entity nearest = null;
double best = Double.MAX_VALUE;
for (Entity e : world.entities()) {
    if (e == player) continue;
    double d = e.squaredDistanceTo(player);
    if (d < best) { best = d; nearest = e; }
}
```

### Other hot-path habits
- Compare **squared distances**; skip the `sqrt` unless you need the real distance.
- Use primitive arrays or primitive streams, not `List<Integer>`.
- Hoist constants and lambdas that capture nothing out of the loop.
- Don't build strings (`"x" + y`) unless you're going to show them.

### But measure
The JIT can sometimes remove allocations (escape analysis), and a readable stream in cold code is the right choice. Optimise the paths a profiler or your frame timer says are hot.

:::modding
Render-thread mixins run for every frame and sometimes every entity per frame. That's where loops beat streams in a mod — and where allocation-heavy code causes the micro-stutters people blame on "bad FPS".
:::

:::quiz hot-sqrt
You only need to know which of many points is nearest. What can you skip?
- [ ] The comparison
- [x] `Math.sqrt`: comparing squared distances gives the same winner
- [ ] The loop
> Square root is monotonic, so the nearest point by squared distance is the nearest by distance.
:::
