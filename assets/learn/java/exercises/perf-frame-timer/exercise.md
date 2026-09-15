---
title: Frame timing with warm-up
lesson: perf-measuring
minutes: 15
needs: access-modifiers, arithmetic, arrays, boolean-logic, classes-objects, compound-assignment, double-division, final-fields, for-loop, if-else, math-helpers, number-literals, primitive-types, widening
---
@@prompt
Write `FrameTimer` in `FrameTimer.java`:

- `FrameTimer(int warmupFrames, int window)`.
- `void record(long frameNanos)` — one frame's duration. The first `warmupFrames` frames are **ignored**; after that, only the most recent `window` frames count.
- `double averageMs()` — the average of the counted frames in milliseconds (`0` when none).
- `double worstMs()` — the longest counted frame in milliseconds (`0` when none).
- `int counted()` — how many frames are currently counted.
@@checks
ignores warm-up: warm-up frames never count
average and worst: average and worst frame are in milliseconds
sliding window: only the newest window frames count
empty: nothing counted gives zeros
@@hint
Count frames seen so far to skip warm-up. Keep the window in an `ArrayDeque<Long>` or a ring buffer `long[]`.
@@hint
Recompute average and worst by looping over the window; divide nanoseconds by `1_000_000.0`.
@@hint
In `record`: `if (seen++ < warmup) return; ring[next] = frameNanos; next = (next + 1) % ring.length; count = Math.min(count + 1, ring.length);` — then loop `i < count` for the total and the worst.
@@explanation
Skipping warm-up frames hides JIT compilation and class loading from the numbers, and a window keeps the stats about recent performance. Reporting the worst frame alongside the average exposes stutter that an average hides.
