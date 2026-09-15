---
title: Object pools vs escape analysis
minutes: 13
exercises: perf-array-pool, perf-pool
teaches: pooling
---
An **object pool** keeps finished objects and hands them out again instead of allocating new ones. It used to be common advice; today it's a specialised tool.

### Why pools are often unnecessary
Modern GCs make short-lived objects cheap, and the JIT's **escape analysis** can remove allocations entirely: if an object never leaves the method (it isn't stored, returned or passed somewhere the JIT can't see), the JIT can put its fields in CPU registers and never allocate it.

```java
double lengthOf(double x, double z) {
    Vec2 v = new Vec2(x, z);        // may never actually be allocated
    return v.length();
}
```

Pools also have real costs: you must **reset** objects correctly, a stale reference to a released object is a nasty bug, and a pool that grows forever is a memory leak.

### When pools do help
- Objects that are expensive to *create* (big buffers, native resources, GPU objects).
- Allocation in code the JIT can't optimise (objects escaping into collections every frame).
- Situations where you've **measured** GC pressure caused by one allocation site.

### A careful pool
Reset on release (so the next user gets a clean object), cap the number kept (so it can't grow forever), and count creations so you can see whether it's working.

### Handing an object to a caller
A pool method can lend an object for the duration of a callback: take a `Consumer<T>`, call `use.accept(object)`, and release the object afterwards in `finally`. An `ArrayDeque` works as the free list: `push` to return an object, `pop` or `poll` to take one.

:::modding
Minecraft pools some things itself (for example `BlockPos.Mutable` reuse in loops, and render buffers). Reusing one `BlockPos.Mutable` while scanning blocks is a good pattern; pooling every `Vec3d` usually isn't.
:::

:::quiz pool-reset
What's the most common bug in hand-written object pools?
- [ ] They're too fast
- [x] A released object isn't reset, or someone keeps using it after releasing it
- [ ] Pools can't be generic
> The next borrower sees leftover state, or two owners share one object. Resetting on release and discipline around references are essential.
:::
