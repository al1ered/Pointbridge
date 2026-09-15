---
title: Ticks and seconds
lesson: basics-types
minutes: 6
---
@@prompt
Minecraft runs at **20 ticks per second**. In `Main.java`, finish the two methods:

- `static double ticksToSeconds(int ticks)` — `20` ticks is `1.0` second, `30` ticks is `1.5`.
- `static int secondsToTicks(double seconds)` — round to the **nearest** tick, so `1.5` seconds is `30` ticks and `0.08` seconds is `2` ticks (1.6 rounds up).
@@checks
ticks to seconds: whole seconds convert exactly
fractions are kept: 5 ticks is a quarter of a second, not 0
seconds to ticks: rounds to the nearest tick
@@hint
Integer division drops the fraction. What happens to `5 / 20`?
@@hint
Divide by `20.0` instead of `20` so the division happens in `double`.
@@hint
`Math.round(double)` returns a `long`; cast it to `int` for the second method.
@@explanation
Dividing by the `double` literal `20.0` promotes the whole expression to `double`, so fractions survive. For the reverse, multiply and round: `Math.round` gives the nearest whole number as a `long`, which is safe to cast because tick counts are small.
