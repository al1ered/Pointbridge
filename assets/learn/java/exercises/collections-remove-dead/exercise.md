---
title: Remove dead entities
lesson: collections-lists
minutes: 7
---
@@prompt
`Entity.java` (given) is `record Entity(String name, double health)`. In `Main.java` write:

- `static void removeDead(List<Entity> entities)` — removes, **in place**, every entity with `health <= 0`.
- `static List<String> names(List<Entity> entities)` — a new list of their names in the same order.
@@checks
removes in place: dead entities disappear from the same list
keeps the order: survivors stay in order
names: names are listed in order
@@hint
`entities.removeIf(e -> e.health() <= 0);` removes in place without an iterator error.
@@hint
For `names`, create a new `ArrayList` and add each `e.name()`.
@@explanation
`removeIf` uses the list's own safe removal and keeps the survivors in order. Building `names` into a fresh list leaves the input untouched.
