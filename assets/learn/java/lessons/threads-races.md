---
title: Threads and race conditions
minutes: 14
exercises: threads-background-sum, threads-counter, threads-parallel-sum
teaches: atomics, threads
---
A **thread** runs code at the same time as other threads. Java programs start with one (`main`); games have several — a render thread, a game logic thread, network threads, async loaders.

```java
Thread worker = new Thread(() -> loadTextures());
worker.start();     // runs in parallel
worker.join();      // wait for it to finish
```

### The race
Two threads doing `count++` on a shared field lose updates, because `count++` is really three steps: read, add, write. If both read `5` before either writes, both write `6`.

```java
class Counter {
    int count;
    void increment() { count++; }     // not atomic
}
// 8 threads x 10,000 increments: usually well under 80,000
```

Races are nasty because they're **intermittent**: fine on your machine, broken on a faster CPU or under load.

### The fixes, from simplest
1. **Don't share**: give each thread its own data and combine results at the end.
2. **Use a thread-safe type**: `AtomicInteger`, `ConcurrentHashMap`, `ConcurrentLinkedQueue`. An `AtomicLong count` replaces `count++` with `count.incrementAndGet()` and `count += n` with `count.addAndGet(n)`; `count.get()` reads it.
3. **Lock**: `synchronized` (next lesson).

### Splitting work
When work divides into independent chunks, give each thread a chunk and let it write only its own result slot. No shared mutable state means no locks at all.

### Waiting and interrupts
`thread.join()` throws the checked `InterruptedException` when someone interrupts the waiting thread — usually a request to stop. If you can't pass it on, restore the flag so code further up still sees it: `Thread.currentThread().interrupt();`.

:::modding
The client keeps many objects that aren't thread-safe (`client.world`, entity lists). Reading them from a network thread (a packet handler) while the render thread iterates them is a real source of `ConcurrentModificationException`s and ghost entities.
:::

:::quiz race-increment
Why can two threads calling `count++` on a shared `int` lose increments?
- [x] `count++` reads, adds and writes in separate steps that can interleave
- [ ] `int` fields are copied per thread
- [ ] The JIT removes the second increment
> Between one thread's read and write, another thread can read the old value too; both then write the same result.
:::
