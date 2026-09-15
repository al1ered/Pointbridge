---
title: Damage from sealed hits
lesson: modern-sealed
minutes: 5
needs: interfaces, math-round, narrowing-cast, primitive-types, program-structure, records, sealed-types, static-methods, switch-expression, switch-patterns
---
@@prompt
`Main.java` has `sealed interface Hit permits Melee, Arrow` with two records: `Melee(int strength)` and `Arrow(double speed)`. Finish `static int damage(Hit hit)` with a `switch` over the hit, like the `describe` example:

- a `Melee` does its `strength`;
- an `Arrow` does `speed × 2`, rounded to the nearest whole number.
You'll need sealed interfaces and classes and switching over types.
@@checks
melee damage: a melee hit does its strength
arrow damage: an arrow does twice its speed, rounded
@@hint
`switch (hit)` can have one case per permitted type.
@@hint
`case Melee m -> ...` gives you `m.strength()`; do the same for `Arrow a`.
@@hint
`case Melee m -> m.strength(); case Arrow a -> (int) Math.round(a.speed() * 2);`
@@explanation
Because `Hit` is sealed, the switch knows every possible type, so it needs no `default`. Each case binds the hit to a typed variable, so no casts are needed.
