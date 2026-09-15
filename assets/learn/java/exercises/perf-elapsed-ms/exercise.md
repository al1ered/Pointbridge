---
title: Nanoseconds to milliseconds
lesson: perf-measuring
minutes: 5
needs: number-literals, primitive-types, program-structure, static-methods
---
@@prompt
Finish `static double elapsedMs(long startNs, long endNs)` in `Main.java`: the time between two `System.nanoTime()` readings, in milliseconds, keeping the fraction (1,500,000 ns is `1.5` ms).
@@checks
converts to milliseconds: keeps fractions of a millisecond
@@hint
A millisecond is 1,000,000 nanoseconds.
@@hint
Subtract first, then divide by `1_000_000.0` so the division keeps the fraction.
@@hint
`return (endNs - startNs) / 1_000_000.0;`
@@explanation
Durations come from the difference of two `nanoTime` readings. Dividing by the `double` literal `1_000_000.0` keeps the fractional part.
