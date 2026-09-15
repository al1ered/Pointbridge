---
title: Measuring properly
minutes: 13
exercises: perf-elapsed-ms, perf-stopwatch, perf-frame-timer
teaches: nanotime
---
Guessing about performance is usually wrong. Measure — but measure correctly.

### Use System.nanoTime for durations
`System.currentTimeMillis()` is wall-clock time: it has coarse resolution on some systems and can **jump** when the clock is adjusted. `System.nanoTime()` is a monotonic counter meant for elapsed time.

```java
long start = System.nanoTime();
renderHud();
long elapsedNs = System.nanoTime() - start;
double elapsedMs = elapsedNs / 1_000_000.0;
```

### Warm up, then measure many runs
The JVM starts by interpreting bytecode and compiles hot methods later. The first calls are slow, and the JIT may **deoptimise** and recompile as behaviour changes. So:
- ignore the first iterations (warm-up),
- measure many runs and look at the **average and the worst**,
- for frames, the worst frame matters more than the average — that's the stutter you see.

### Make time injectable
Code that reads the clock directly is hard to test. Pass a `LongSupplier clock` (default `System::nanoTime`) and tests can drive time exactly.

### For serious comparisons
Use JMH (the Java Microbenchmark Harness) — it handles warm-up, forking and statistics. Hand-written loops are fine for rough frame timing, not for proving one method is 3% faster.

### Injecting the clock
Take the time source as a `LongSupplier` instead of calling `System.nanoTime()` directly. Real code passes `System::nanoTime`; a test passes a fake clock. Read it with `clock.getAsLong()`.

:::quiz nanotime
Why is `System.nanoTime()` better than `currentTimeMillis()` for timing a frame?
- [x] It's monotonic and high-resolution, so clock adjustments don't corrupt measurements
- [ ] It returns seconds
- [ ] It's the only one that works on Linux
> Wall-clock time can jump backwards or forwards. `nanoTime` only moves forward and is designed for elapsed-time measurement.
:::
