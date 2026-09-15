---
title: Clamp a value
lesson: basics-flow
minutes: 5
needs: if-else, primitive-types, println, program-structure, static-methods
---
@@prompt
Write `static int clamp(int value, int min, int max)` in `Main.java`. It returns `min` when `value` is below `min`, `max` when it's above `max`, and `value` otherwise. You can assume `min <= max`.
@@checks
inside the range: values between min and max come back unchanged
below the range: values under min become min
above the range: values over max become max
@@hint
There are three cases: below, above, and in between.
@@hint
Check `value < min` first, then `value > max`, and return `value` last.
@@hint
`Math.max(min, Math.min(max, value))` does it in one line — work out why.
@@explanation
Two comparisons cover everything: below the minimum, above the maximum, otherwise the value itself. The one-liner `Math.max(min, Math.min(max, value))` first caps the value at `max`, then lifts it to at least `min`.
