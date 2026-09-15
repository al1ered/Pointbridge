---
title: A counter that survives threads
lesson: threads-races
minutes: 12
needs: access-modifiers, atomics, classes-objects, final-fields, lambda-capture, new-objects, primitive-types
---
@@prompt
Write `SafeCounter` in `SafeCounter.java` with `void increment()`, `void add(int amount)` and `long get()`. It must give the exact total when **many threads** call `increment` and `add` at the same time.

You'll need `incrementAndGet` (see *The fixes, from simplest*).
@@checks
counts on one thread: increment and add work
exact under contention: 8 threads updating at once lose nothing
@@hint
An `AtomicLong` field with `incrementAndGet()` and `addAndGet(amount)` is thread-safe without locks.
@@hint
Alternatively mark the methods `synchronized`; then `get()` must be `synchronized` too.
@@hint
`private final AtomicLong count = new AtomicLong();` then `count.incrementAndGet();`, `count.addAndGet(amount);` and `return count.get();`
@@explanation
Atomic classes do read-modify-write as one indivisible CPU operation (compare-and-set), so no update is lost. `synchronized` methods work as well by letting only one thread touch the field at a time.
