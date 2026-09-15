---
title: A main-thread task queue
lesson: threads-game
minutes: 15
needs: access-modifiers, boolean-logic, break-continue, classes-objects, compound-assignment, final-fields, for-loop, functional-interfaces, if-else, new-objects, primitive-types, string-concat, thread-handoff, threads, try-catch-basics
---
@@prompt
Write `MainThreadQueue` in `MainThreadQueue.java`:

- The thread that **creates** the queue is its main thread.
- `void execute(Runnable task)` — callable from **any** thread.
- `boolean isMainThread()` — whether the caller is the main thread.
- `int runPending()` — called on the main thread: runs, in order, the tasks that were queued **when it started**, and returns how many ran. Tasks queued by those tasks wait for the next call. A task that throws doesn't stop the others (it still counts as run).

You'll need handing work to the game thread and `System.err` (see *Details that matter* and *Reporting errors from a queue*).
@@checks
runs in order: queued tasks run in the order they were added
tasks from other threads: tasks from many threads are all run exactly once
new tasks wait: tasks added while draining run on the next call
failures don't stop the queue: a throwing task doesn't prevent the rest
main thread check: isMainThread is true only on the creating thread
@@hint
Use a `ConcurrentLinkedQueue<Runnable>` and remember `Thread.currentThread()` in the constructor.
@@hint
In `runPending`, read `int n = queue.size()` first and poll at most `n` tasks; wrap each `run()` in `try/catch (RuntimeException e)`.
@@explanation
A concurrent queue lets any thread add work safely, and draining only the tasks present at the start keeps self-rescheduling tasks from looping forever. Catching per task keeps one bad callback from starving the rest.
