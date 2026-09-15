---
title: The nearest target, maybe
lesson: errors-optional
minutes: 12
needs: boolean-logic, collections-basics, comparators, lambda-basics, optional, primitive-types, program-structure, static-methods, streams
---
@@prompt
`Target.java` (given) is `record Target(String name, double distance)`. In `Main.java` write:

- `static Optional<Target> nearest(List<Target> targets)` — the nearest target, or empty for an empty list.
- `static String nameOrNone(Optional<Target> target)` — the target's name, or `none`.
- `static Optional<Target> nearestWithin(List<Target> targets, double range)` — the nearest target **if** it is within `range` (inclusive), otherwise empty.
@@checks
nearest: the closest target is found
empty list: no targets gives an empty Optional
name or none: a name for a target and none otherwise
within range: the nearest target counts only when it's in range
@@hint
`targets.stream().min(Comparator.comparingDouble(Target::distance))` already returns an `Optional`.
@@hint
`nameOrNone` is `target.map(Target::name).orElse("none")`; `nearestWithin` is `nearest(targets).filter(t -> t.distance() <= range)`.
@@explanation
`Optional` makes "maybe no result" explicit and composable: `min` produces one, `map` transforms it, `filter` narrows it, and `orElse` ends the chain with a default. No `null` checks appear anywhere.
