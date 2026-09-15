---
title: A pool of buffers
lesson: perf-pooling
minutes: 5
needs: access-modifiers, arrays, boolean-logic, classes-objects, final-fields, new-objects, primitive-types, special-collections, ternary
---
@@prompt
Finish `BufferPool.java`, which reuses `int[16]` buffers:

- `int[] take()` — a buffer from the free list if there is one (`poll`), otherwise a new `int[16]`.
- `void give(int[] buffer)` — puts a buffer back on the free list (`push`).
You'll need `push` (see *ArrayDeque: queues, stacks and sliding windows* in *EnumMap, EnumSet, ArrayDeque and PriorityQueue*).
@@checks
new buffers: an empty pool makes a 16-slot buffer
reuses returned buffers: a buffer given back is the one taken next
@@hint
The `ArrayDeque free` is the list of buffers nobody is using.
@@hint
`free.poll()` returns `null` when it's empty.
@@hint
`int[] b = free.poll(); return b != null ? b : new int[16];` and `free.push(buffer);`
@@explanation
Taking from the free list first means a buffer that was given back is reused instead of allocating a new one.
