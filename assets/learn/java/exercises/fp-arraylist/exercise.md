---
title: The module list text
lesson: fp-streams
minutes: 12
needs: collections-basics, comparators, lambda-basics, program-structure, static-methods, streams
---
@@prompt
A HUD "arraylist" shows enabled modules, longest name first. `ModuleInfo.java` (given) is `record ModuleInfo(String name, boolean enabled)`.

Write `static String arraylist(List<ModuleInfo> modules)` in `Main.java`: the names of **enabled** modules, sorted by name length (longest first) and then alphabetically, joined with a newline (`\n`), with no trailing newline. No enabled modules gives `""`.

You'll need `reversed`, `sorted`, `Collectors.joining` and `Comparator.naturalOrder` (see *Building comparators* in *Comparable and Comparator*, *Common steps* and *Collectors*).
@@checks
only enabled modules: disabled modules are left out
longest first: names are ordered by length, longest first
ties alphabetical: equal lengths sort alphabetically
empty: no enabled modules gives an empty string
@@hint
`filter(ModuleInfo::enabled)`, then `map(ModuleInfo::name)`.
@@hint
Sort with `Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder())` and finish with `Collectors.joining("\n")`.
@@explanation
Filter, map, sort, join: each step reads as the rule it implements. `reversed()` applies only to the comparator it's called on, so the tie-break keeps normal alphabetical order.
