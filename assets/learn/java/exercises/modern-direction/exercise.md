---
title: Directions that know how to turn
lesson: modern-enums
minutes: 12
needs: access-modifiers, arithmetic, arrays, boolean-logic, enums, final-fields, for-each, if-else, primitive-types, static-methods, this-keyword
---
@@prompt
Finish `Direction.java`. The constants `NORTH`, `EAST`, `SOUTH`, `WEST` each have a step `dx` and `dz` (`NORTH` is `0, -1`, `EAST` is `1, 0`, `SOUTH` is `0, 1`, `WEST` is `-1, 0`). Add:

- `int dx()` and `int dz()`.
- `Direction clockwise()` — `NORTH` becomes `EAST`, `WEST` becomes `NORTH`.
- `Direction opposite()`.
- `static Direction fromStep(int dx, int dz)` — the direction with that step, or `null` if none.
@@checks
steps: each direction has its dx and dz
clockwise: turning clockwise goes N, E, S, W and wraps
opposite: opposite directions point the other way
from a step: a step finds its direction, and an unknown step gives null
@@hint
Give the enum a constructor `Direction(int dx, int dz)` and store both.
@@hint
`values()[(ordinal() + 1) % 4]` turns clockwise when the constants are declared in clockwise order. `opposite()` is two turns.
@@explanation
Keeping the step on each constant makes movement and lookup table-free: `fromStep` just compares fields. Turning uses the declaration order — acceptable here because the order *is* the meaning, and it's defined in one place.
