---
title: One task in a pool
lesson: threads-executors
minutes: 5
needs: exceptions, executors, lambda-basics, primitive-types, program-structure, static-methods, try-catch-basics
---
@@prompt
Finish `static int squareInPool(int x)` in `Main.java`: create a pool with `Executors.newFixedThreadPool(1)`, `submit` a task that computes `x * x`, wait for the result with `get()`, and always shut the pool down — the shape of the first example in this lesson.
You'll need executors, futures and CompletableFuture, `shutdown`, `submit` and `Executors.newFixedThreadPool` (see *CompletableFuture*).
@@checks
computes the square: the task's result comes back
@@hint
`submit` with a lambda that returns a value gives you a `Future`.
@@hint
`future.get()` waits for the result; put `pool.shutdown()` in `finally`.
@@hint
`ExecutorService pool = Executors.newFixedThreadPool(1); try { return pool.submit(() -> x * x).get(); } finally { pool.shutdown(); }`
@@explanation
`submit` runs the lambda on a pool thread and returns a `Future`; `get()` blocks until it's done. Shutting the pool down in `finally` makes sure its thread never keeps the program alive.
