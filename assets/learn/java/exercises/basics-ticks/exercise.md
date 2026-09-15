---
title: Ticks and seconds
lesson: basics-types
minutes: 10
needs: double-division, integer-division, math-round, narrowing-cast, primitive-types, println, program-structure, static-methods
---
@@prompt
Minecraft runs at **20 ticks per second**. In `Main.java`, finish the two methods:

- `static double ticksToSeconds(int ticks)` — `20` ticks is `1.0` second, `30` ticks is `1.5`, and `5` ticks is `0.25`.
- `static int secondsToTicks(double seconds)` — round to the **nearest** tick, so `1.5` seconds is `30` ticks and `0.08` seconds is `2` ticks (1.6 rounds up).

You'll need a division that keeps the fraction, `Math.round` and an `(int)` cast (see *Converting between numbers*).
@@checks
ticks to seconds: whole seconds convert exactly
fractions are kept: 5 ticks is a quarter of a second, not 0
seconds to ticks: rounds to the nearest tick
@@hint
Try `ticksToSeconds(5)` in your head. If both sides of the division are `int`, what happens to the fraction?
@@hint
For the first method, divide by `20.0` instead of `20`. For the second, `Math.round` finds the nearest whole number.
@@hint
`Math.round(seconds * 20)` gives a `long`, so write `return (int) Math.round(seconds * 20);`.
@@explanation
Dividing by the `double` literal `20.0` promotes the whole expression to `double`, so fractions survive. For the reverse, multiply and round: `Math.round` gives the nearest whole number as a `long`, which is safe to cast because tick counts are small. A plain `(int)` cast would chop `1.6` down to `1` instead of rounding it.
