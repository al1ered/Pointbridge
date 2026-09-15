---
title: A validated target record
lesson: modern-records
minutes: 8
---
@@prompt
Write the record `Target(String name, double health, double distance)` in `Target.java`:

- A compact constructor that throws `IllegalArgumentException` when `name` is `null` or blank, or `health` or `distance` is negative.
- `boolean inRange(double range)` — `true` when `distance` is at most `range`.
- `Target withHealth(double health)` — a copy with a different health (validated too).
@@checks
components: accessors return the values
validation: blank names and negative numbers throw
in range: the boundary counts as in range
withHealth: returns a changed copy and validates it
records compare by value: equal components make equal records
@@hint
A compact constructor is written `Target { ... }` with no parameter list.
@@hint
`withHealth` is `return new Target(name, health, distance);` — the compact constructor validates it for free.
@@explanation
The compact constructor is the single gate every `Target` passes through, including copies made by `withHealth`. The generated `equals`, `hashCode` and accessors come from the record declaration.
