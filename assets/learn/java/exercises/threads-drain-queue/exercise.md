---
title: Run everything queued
lesson: threads-game
minutes: 5
needs: boolean-logic, functional-interfaces, program-structure, static-methods, threads, while-loop
---
@@prompt
Finish `static void runQueued(Queue<Runnable> tasks)` in `Main.java`: take tasks off the queue one at a time with `poll()` and run each, in order, until the queue is empty — the loop the main thread runs every tick in this lesson.
You'll need `poll` and `run` (see *PriorityQueue* in *EnumMap, EnumSet, ArrayDeque and PriorityQueue*).
@@checks
runs every task in order: all tasks run once, oldest first, and the queue ends empty
@@hint
`poll()` returns `null` when the queue is empty.
@@hint
Keep polling in a `while` loop and call `run()` on each task.
@@hint
`Runnable task; while ((task = tasks.poll()) != null) task.run();`
@@explanation
`poll` removes and returns the head of the queue, or `null` once it's empty, so the loop runs exactly the tasks that were queued, in order.
