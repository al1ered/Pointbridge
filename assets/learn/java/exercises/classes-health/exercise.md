---
title: Health with rules
lesson: classes-encapsulation
minutes: 12
needs: access-modifiers, boolean-logic, classes-objects, final-fields, if-else, math-helpers, new-objects, primitive-types, string-concat, this-keyword, throw-illegal-argument
---
@@prompt
Write `Health` in `Health.java`:

- `Health(int max)` — starts at full health. `max` below `1` throws `IllegalArgumentException`.
- `int current()` and `int max()`.
- `void damage(int amount)` — lowers health, never below `0`. A negative `amount` throws `IllegalArgumentException`.
- `void heal(int amount)` — raises health, never above `max`. A negative `amount` throws `IllegalArgumentException`.
- `boolean isDead()` — `true` at `0`.

You'll need throwing IllegalArgumentException and IllegalStateException (see *Fail fast on bad input*).
@@checks
starts full: current equals max after construction
damage and heal: amounts are applied
bounds: health stays between 0 and max
dead at zero: isDead is true only at 0
bad input: negative amounts and a max below 1 throw IllegalArgumentException
@@hint
Keep `current` and `max` private. Check the argument at the start of each method and throw if it's negative.
@@hint
`Math.max(0, current - amount)` and `Math.min(max, current + amount)` keep the bounds.
@@explanation
The class never lets `current` leave `0..max`: every change is clamped, and nonsense arguments are rejected before anything changes. Callers can read the state but can't break it.
