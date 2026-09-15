---
title: Distances in 2D and 3D
lesson: basics-methods
minutes: 12
needs: math-helpers, overloading, primitive-types, println, program-structure, static-methods
---
@@prompt
Finish the two **overloads** of `distance` in `Main.java`:

- `static double distance(double x1, double z1, double x2, double z2)` — the straight-line distance on the ground plane.
- `static double distance(double x1, double y1, double z1, double x2, double y2, double z2)` — the distance in 3D.

Both return the Euclidean distance (`Math.sqrt` of the summed squared differences).

You'll need `Math.sqrt` (see *The Math class* in *Types, numbers and conversions*).
@@checks
distance on the ground: the four-parameter version measures x and z
distance in 3D: the six-parameter version includes height
same point: a point is at distance 0 from itself
@@hint
Pythagoras: square each difference, add them, take the square root.
@@hint
`Math.sqrt(dx * dx + dz * dz)` is the 2D case. The 3D one just adds `dy * dy`.
@@explanation
Both overloads compute the square root of the summed squared differences. Java picks the overload by the number of arguments. `Math.hypot(dx, dz)` is an alternative for the 2D case that avoids overflow for huge values.
