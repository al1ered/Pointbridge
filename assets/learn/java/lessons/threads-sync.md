---
title: synchronized, volatile and atomics
minutes: 14
exercises: threads-chat-log, threads-cooldown
teaches: synchronized-volatile
---
### synchronized
A `synchronized` block lets only one thread at a time run code guarded by the same **lock object**. Every access to the shared state — reads too — must hold the lock.

```java
private final Object lock = new Object();
private final List<String> log = new ArrayList<>();

void add(String line) {
    synchronized (lock) { log.add(line); }
}

List<String> snapshot() {
    synchronized (lock) { return List.copyOf(log); }
}
```

Keep locked sections short, never call unknown code (callbacks, listeners) while holding a lock, and always acquire multiple locks in the same order to avoid **deadlock**.

### volatile
A `volatile` field guarantees every thread sees the latest written value. It's right for a simple flag set by one thread and read by another (`volatile boolean running`). It does **not** make `count++` safe.

### Atomics and compare-and-set
`AtomicInteger`, `AtomicLong`, `AtomicBoolean` and `AtomicReference` offer `compareAndSet(expected, next)`: "set it to `next` only if it's still `expected`". It's the building block for lock-free code:

```java
boolean tryClaim(AtomicBoolean claimed) {
    return claimed.compareAndSet(false, true);   // exactly one caller ever gets true
}
```

When a check-then-act must be atomic ("if cooldown has passed, start a new one"), compare-and-set or a lock is required; a `volatile` field alone still races.

:::quiz volatile-counter
Is `volatile int count; count++` safe across threads?
- [ ] Yes, volatile makes it atomic
- [x] No, volatile only makes the latest value visible; the increment still races
- [ ] Only on a single CPU
> `volatile` fixes visibility, not atomicity. Use `AtomicInteger` or a lock for compound updates.
:::
