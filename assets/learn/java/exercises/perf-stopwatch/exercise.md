---
title: A testable stopwatch
lesson: perf-measuring
minutes: 12
needs: access-modifiers, boolean-logic, classes-objects, final-fields, functional-interfaces, if-else, new-objects, number-literals, primitive-types, this-keyword, throw-illegal-argument
---
@@prompt
Write `Stopwatch` in `Stopwatch.java`. It reads time from a clock you pass in, so it can be tested:

- `Stopwatch(LongSupplier clockNanos)`.
- `void start()` — starts (or restarts) timing.
- `long stop()` — stops and returns the nanoseconds since `start()`. Calling `stop()` when not running throws `IllegalStateException`.
- `double lastMillis()` — the last stopped duration in milliseconds (`0` before any).
- `boolean running()`.

You'll need `getAsLong` (see *Injecting the clock*).
@@checks
measures with the clock: stop returns the elapsed clock time
milliseconds: lastMillis converts nanoseconds with the fraction kept
state: running reflects start and stop
stop without start: stop when not running throws IllegalStateException
@@hint
Remember `startNanos` in `start()` and set a `running` flag.
@@hint
`lastMillis` is `lastNanos / 1_000_000.0` — divide by a `double` to keep the fraction.
@@explanation
Injecting the clock makes timing deterministic in tests, while production code passes `System::nanoTime`. Converting with a `double` divisor keeps sub-millisecond precision that integer division would discard.
