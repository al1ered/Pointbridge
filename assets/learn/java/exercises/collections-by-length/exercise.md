---
title: Shortest names first
lesson: collections-sorting
minutes: 5
needs: collections-basics, comparators, lambda-basics, new-objects, program-structure, static-methods
---
@@prompt
Finish `static List<String> byLength(List<String> names)` in `Main.java`: return a **new** list with the names sorted from shortest to longest. Names of the same length keep their original order, and the caller's list must not change. You'll need `Comparator.comparingInt` (see *Building comparators*).
@@checks
sorted by length: shorter names come first, ties keep their order
original untouched: the caller's list is not reordered
@@hint
Copy first, then sort the copy.
@@hint
`Comparator.comparingInt(String::length)` orders by length; `List.sort` keeps ties in order.
@@hint
`List<String> copy = new ArrayList<>(names); copy.sort(Comparator.comparingInt(String::length)); return copy;`
@@explanation
`comparingInt` builds a comparator from a key without boxing, and `List.sort` is stable, so equal lengths stay in their original order. Sorting a copy leaves the caller's list alone.
