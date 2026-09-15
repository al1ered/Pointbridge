---
title: Count without a stream
lesson: fp-hot-loops
minutes: 5
needs: arrays, compound-assignment, for-each, if-else, primitive-types, program-structure, static-methods
---
@@prompt
This runs every frame, so write it as a plain loop with no stream and no allocation. Finish `static int countAlive(int[] health)` in `Main.java`: how many entries are above zero.
@@checks
counts alive entries: entries above zero are counted
no allocation [structure]: the method allocates nothing per call
@@hint
A counting loop over an `int[]` doesn't create any objects.
@@hint
Keep an `int count` and add one when `health[i] > 0`.
@@hint
`int count = 0; for (int h : health) if (h > 0) count++; return count;`
@@explanation
A primitive loop over an array reads values in place, so there's nothing for the garbage collector to clean up afterwards — unlike a stream, which creates pipeline objects every call.
