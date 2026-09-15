---
title: Nearest point without garbage
lesson: fp-hot-loops
minutes: 15
needs: arrays, compound-assignment, for-loop, if-else, overflow, primitive-types, program-structure, static-methods
---
@@prompt
Positions are stored in two parallel arrays, `xs[i]` and `zs[i]`. Write `static int nearestIndex(double[] xs, double[] zs, double px, double pz)` in `Main.java`: the index of the point nearest to `(px, pz)`, `-1` when there are no points, and the **lowest index** when two are equally near.

This runs every frame, so it must **not allocate anything** — the check measures the memory it allocates over many calls.
@@checks
finds the nearest: returns the index of the closest point
ties and empty: equal distances give the lowest index and no points give -1
no allocation [structure]: 200,000 calls allocate practically nothing
@@hint
A plain `for` loop over the indices, tracking the best squared distance and its index.
@@hint
Streams, `Optional`s, boxed `Double`s and lambdas capturing variables all allocate. Local primitives don't.
@@hint
`int best = -1; double bestDistance = Double.MAX_VALUE; for (int i = 0; i < xs.length; i++) { double dx = xs[i] - px, dz = zs[i] - pz; double d = dx * dx + dz * dz; if (d < bestDistance) { bestDistance = d; best = i; } } return best;`
@@explanation
Tracking the best index and squared distance in two local variables needs no objects at all. Using `<` (not `<=`) keeps the lowest index on ties, and skipping `sqrt` is both faster and gives the same answer.
