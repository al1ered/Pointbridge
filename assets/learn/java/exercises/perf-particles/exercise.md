---
title: Particles in parallel arrays
lesson: perf-allocation
minutes: 20
needs: access-modifiers, arrays, boolean-logic, break-continue, classes-objects, compound-assignment, final-fields, for-loop, if-else, primitive-types
---
@@prompt
Write `Particles` in `Particles.java` using **parallel `float` arrays** (no particle objects):

- `Particles(int capacity)`.
- `boolean spawn(float x, float y, float vx, float vy, float life)` — adds a particle; returns `false` (and adds nothing) when full.
- `void update(float dt)` — every particle loses `dt` life; particles at `0` life or less are removed (order doesn't matter); the rest move by `velocity * dt`.
- `int count()`, `float x(int index)`, `float y(int index)` for live particles `0..count-1`.

`update` runs every frame, so it must **not allocate**.
@@checks
spawn and read: spawned particles are readable
capacity limit: spawning past capacity fails
movement: update moves particles by velocity times dt
removal: dead particles are removed and the rest keep their data
no allocation [structure]: thousands of updates allocate practically nothing
@@hint
Fields: `final float[] x, y, vx, vy, life;` all of length `capacity`, and `int count`.
@@hint
To remove index `i`, copy index `count - 1` into `i` for every array, decrement `count`, and process `i` again.
@@hint
`int last = --count; x[i] = x[last]; y[i] = y[last]; vx[i] = vx[last]; vy[i] = vy[last]; life[i] = life[last]; continue;` — and only `i++` when the particle survived.
@@explanation
Parallel primitive arrays hold all particle data without a single object per particle, and swap-remove deletes in constant time. The update loop only touches primitives, so it produces no garbage no matter how many frames run.
