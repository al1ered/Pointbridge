---
title: A sum with no boxes
lesson: perf-boxing
minutes: 5
needs: arrays, compound-assignment, for-each, primitive-types, program-structure, static-methods
---
@@prompt
Finish `static long total(int[] values)` in `Main.java` using a primitive `long` accumulator — no `Long`, no `List<Integer>`. The total can be bigger than an `int` can hold.
@@checks
adds everything: the sum is right, even past the int range
@@hint
A `long` variable holds the running total without any objects.
@@hint
Start at `0` and add each value in a for-each loop.
@@hint
`long sum = 0; for (int v : values) sum += v; return sum;`
@@explanation
A primitive `long` is just 8 bytes on the stack. Using `Long sum` instead would box a new object on every `+=`.
