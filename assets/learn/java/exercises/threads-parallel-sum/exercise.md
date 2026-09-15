---
title: Sum in parallel
lesson: threads-races
minutes: 15
needs: arrays, collections-basics, compound-assignment, for-each, for-loop, if-else, lambda-basics, math-helpers, new-objects, primitive-types, program-structure, static-methods, string-concat, threads, throw-illegal-argument, try-catch-basics
---
@@prompt
Write `static long parallelSum(int[] values, int threads)` in `Main.java`. Split `values` into `threads` roughly equal chunks, sum each chunk on **its own platform thread** (`new Thread(...)`), wait for them all, and return the total. The result must equal a normal sum for any number of threads, including more threads than values. `threads` below `1` throws `IllegalArgumentException`.

You'll need `interrupt` and `Thread.currentThread` (see *Waiting and interrupts*).
@@checks
same as a plain sum: the parallel total matches the sequential total
awkward splits: more threads than values and uneven chunks work
uses threads [structure]: the work runs on its own threads
bad thread count: fewer than 1 thread throws
@@hint
Give each thread its own slot in a `long[] results` array — no sharing, no locks.
@@hint
Chunk `i` covers indexes `from = i * size` to `Math.min(values.length, from + size)` where `size` is `(values.length + threads - 1) / threads`; call `join()` on every thread before adding up `results`.
@@explanation
Each thread reads its own slice and writes only its own result slot, so nothing is shared and no locking is needed. `join` waits for every thread before the results are combined.
