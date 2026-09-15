---
title: A log several threads can write
lesson: threads-sync
minutes: 5
needs: access-modifiers, classes-objects, collections-basics, final-fields, immutability, new-objects, synchronized-volatile
---
@@prompt
Finish `ChatLog.java` so many threads can use it at once, like the `synchronized` example:

- `void add(String line)` appends a line.
- `List<String> snapshot()` returns a copy of all lines.

Both must hold the same lock.
You'll need synchronized, volatile and compare-and-set (see *synchronized*).
@@checks
adds lines: lines come back in the snapshot
safe with many threads: 4 threads adding 2,000 lines each lose nothing
@@hint
`ArrayList` isn't safe when several threads add at once.
@@hint
Mark both methods `synchronized`, so only one thread is inside either at a time.
@@hint
`synchronized void add(String line) { lines.add(line); }` and `synchronized List<String> snapshot() { return List.copyOf(lines); }`
@@explanation
`synchronized` methods lock on the object itself, so an `add` and a `snapshot` never run at the same time. The snapshot is a copy, so callers can read it without holding the lock.
