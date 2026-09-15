---
title: Remove short names
lesson: collections-lists
minutes: 5
needs: collections-basics, lambda-basics, list-api, program-structure, static-methods
---
@@prompt
Finish `static void removeShort(List<String> names)` in `Main.java`: remove every name with fewer than 3 characters from the list itself. Use `removeIf` with a lambda (see *Lambdas in one minute* and *Removing while iterating*).
You'll need lambdas and method references in one minute, removeIf, iterators and LinkedHashSet and `removeIf` (see *Lambdas in one minute* and *Removing while iterating*).
@@checks
removes short names: names under 3 characters are gone, the rest stay in order
@@hint
Removing inside a for-each loop throws; there's a method made for this.
@@hint
`removeIf` takes a lambda that answers "should this one go?".
@@hint
`names.removeIf(name -> name.length() < 3);`
@@explanation
`removeIf` walks the list for you and removes the elements the lambda says yes to, without the `ConcurrentModificationException` a for-each loop would cause.
