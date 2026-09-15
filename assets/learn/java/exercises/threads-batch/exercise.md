---
title: Run a batch on a pool
lesson: threads-executors
minutes: 15
needs: collections-basics, exceptions, executors, for-each, functional-interfaces, new-objects, primitive-types, program-structure, static-methods, threads, throw-illegal-argument, try-catch-basics
---
@@prompt
Write `static List<Integer> computeAll(List<Callable<Integer>> tasks, int threads)` in `Main.java`:

- Runs the tasks on an `ExecutorService` with `threads` threads, **in parallel**.
- Returns the results in the **same order** as the tasks.
- If any task throws, throw an `IllegalStateException` whose cause is **that task's exception** (not the `ExecutionException` wrapper).
- The executor is shut down before the method returns, in every case.

You'll need `getCause` and `shutdownNow` (see *Shutting down*).
@@checks
results in order: results come back in task order
runs in parallel [structure]: slow tasks overlap instead of running one by one
task failure: a failing task's exception becomes the cause of an IllegalStateException
@@hint
Submit everything first into a `List<Future<Integer>>`, then call `get()` on each in order.
@@hint
Catch `ExecutionException e` and `throw new IllegalStateException("task failed", e.getCause());`. Put `shutdown()`/`shutdownNow()` in a `finally`.
@@explanation
Submitting all tasks before calling `get` lets them run concurrently, while reading futures in list order keeps results ordered. Unwrapping `ExecutionException` gives callers the real failure, and `finally` guarantees the pool's threads don't leak.
