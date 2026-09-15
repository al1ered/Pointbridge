---
title: Pick targets in order
lesson: collections-sorting
minutes: 12
needs: collections-basics, comparators, lambda-basics, new-objects, program-structure, static-methods
---
@@prompt
`Target.java` (given) is `record Target(String name, double distance, double health)`. Write `static List<Target> sortTargets(List<Target> targets)` in `Main.java`. It returns a **new** list sorted by:

1. `distance`, nearest first,
2. then `health`, lowest first,
3. then `name` alphabetically.

The input list must not change.

You'll need `thenComparing`, `thenComparingDouble` and `Comparator.comparingDouble` (see *Building comparators*).
@@checks
nearest first: targets are ordered by distance
ties broken by health: equal distances put lower health first
then by name: equal distance and health sort by name
input unchanged: the original list keeps its order
@@hint
`Comparator.comparingDouble(Target::distance).thenComparingDouble(Target::health).thenComparing(Target::name)`.
@@hint
Sort a copy: `List<Target> sorted = new ArrayList<>(targets); sorted.sort(order);`.
@@explanation
A comparator chain reads like the rules. Copying before sorting keeps the caller's list intact; `stream().sorted(order).toList()` is an equally good way to get a new sorted list.
