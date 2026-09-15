---
title: A cooldown timer
lesson: classes-basics
minutes: 12
needs: access-modifiers, boolean-logic, classes-objects, compound-assignment, final-fields, if-else, primitive-types, this-keyword
---
@@prompt
Write the `Cooldown` class in `Cooldown.java` for abilities that can only be used every few ticks:

- `Cooldown(int ticks)` — how many ticks the cooldown lasts.
- `boolean ready()` — `true` when the ability can be used.
- `void trigger()` — the ability was used: it isn't ready again until `ticks` calls to `tick()` have happened.
- `void tick()` — one game tick passes.

A new cooldown is ready straight away. Extra `tick()` calls while ready change nothing.
@@checks
starts ready: a new cooldown is ready
not ready after trigger: triggering makes it wait
ready after enough ticks: it becomes ready after exactly the given number of ticks
extra ticks are harmless: ticking while ready doesn't bank time
@@hint
Keep a field with the ticks left. `ready()` is true when it's `0`.
@@hint
`trigger()` sets the ticks left to the full length; `tick()` lowers it by one, but not below `0`.
@@hint
`ready()` is `return remaining == 0;`, `trigger()` is `remaining = ticks;`, and `tick()` is `if (remaining > 0) remaining--;`
@@explanation
One counter models the whole thing: `trigger` sets it to the duration, `tick` counts down and stops at zero, and `ready` checks for zero. Clamping at zero stops idle ticks from building up credit.
