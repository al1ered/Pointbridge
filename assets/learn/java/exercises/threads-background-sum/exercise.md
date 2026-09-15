---
title: Sum on another thread
lesson: threads-races
minutes: 5
needs: arrays, atomics, exceptions, for-each, lambda-basics, lambda-capture, new-objects, primitive-types, program-structure, static-methods, threads
---
@@prompt
Finish `static long sumInBackground(int[] values)` in `Main.java`. Start one `Thread` that adds every value to the `AtomicLong total`, wait for it with `join()`, then return the total — like the first example in this lesson.
You'll need threads, start and join, atomic counters for threads, `addAndGet` and `join` (see *The race*, *The fixes, from simplest* and *Everyday methods* in *Strings and StringBuilder*).
@@checks
sums on a thread: the total matches the values
@@hint
Create the thread with a lambda, `start()` it, then `join()` it before reading the result.
@@hint
Inside the lambda, loop over `values` and call `total.addAndGet(v)`.
@@hint
`Thread worker = new Thread(() -> { for (int v : values) total.addAndGet(v); }); worker.start(); worker.join(); return total.get();`
@@explanation
`start()` runs the lambda on a new thread and `join()` waits until it's done, so reading `total` afterwards is safe. The `AtomicLong` makes the hand-off between the two threads safe too.
