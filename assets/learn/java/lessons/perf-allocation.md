---
title: Allocation, garbage and per-frame code
minutes: 14
exercises: perf-move-in-place, perf-particles, perf-hud-text
teaches: allocation
---
Allocating an object in Java is fast — a pointer bump. The cost comes later: the **garbage collector** has to find and reclaim it. Short-lived garbage is cheap per object, but code that runs every frame multiplies it by 144 frames a second and hundreds of entities. The result is frequent collections and, with some collectors or big heaps, visible **stutter**.

### Where per-frame allocations hide
- `new Vec3d(...)` / `new Color(...)` for temporary maths
- lambdas that capture variables, iterators (`for (X x : list)` on a `List` creates one), streams
- boxing: `List<Integer>`, `Map<String, Double>`
- string building: `"FPS: " + fps` every frame
- varargs calls: `String.format("%d", x)` creates an array and boxes `x`

### Techniques
- **Reuse mutable scratch objects** owned by the renderer instead of creating temporaries.
- **Structure of arrays**: store many small things (particles, trail points) in parallel primitive arrays: `float[] x, y, vx, vy`. No objects at all, and the CPU cache loves it.
- **Swap-remove**: to delete element `i` from an unordered array, copy the last element into slot `i` and shrink the count. O(1), no shifting.
- **Cache derived text** and rebuild only when the value changes.

```java
// structure of arrays, updated without allocating
for (int i = 0; i < count; ) {
    life[i] -= dt;
    if (life[i] <= 0) { removeAt(i); continue; }   // swap-remove, don't advance i
    x[i] += vx[i] * dt;
    y[i] += vy[i] * dt;
    i++;
}
```

:::modding
Trails, particles, damage numbers and ESP boxes are all "many small short-lived things drawn every frame" — the classic place where arrays and reuse turn a stuttering module into a smooth one.
:::

:::quiz perf-swap-remove
Why does the particle loop above not `i++` after removing?
- [ ] It's a typo
- [x] The last element was moved into slot `i`, so slot `i` must be processed again
- [ ] Removing already advances the index
> Swap-remove puts a not-yet-processed element at the current index. Advancing would skip it.
:::
