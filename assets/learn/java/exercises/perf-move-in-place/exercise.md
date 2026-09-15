---
title: Move particles in place
lesson: perf-allocation
minutes: 5
needs: arrays, compound-assignment, for-loop, primitive-types, program-structure, static-methods
---
@@prompt
Particles live in parallel arrays: `x[i]` is a position and `vx[i]` its speed. Finish `static void move(double[] x, double[] vx, double dt)` in `Main.java`: add `vx[i] * dt` to every `x[i]`, changing the array in place without creating anything.
@@checks
moves every particle: each position moves by its speed times dt
@@hint
No objects needed: just a counting loop over the arrays.
@@hint
Use the same index for `x` and `vx`.
@@hint
`for (int i = 0; i < x.length; i++) x[i] += vx[i] * dt;`
@@explanation
Keeping particles as primitive arrays ("structure of arrays") lets the update loop run without allocating a single object per frame.
