---
title: Count positive numbers of any kind
lesson: generics-wildcards
minutes: 5
needs: collections-basics, compound-assignment, for-each, if-else, primitive-types, program-structure, static-methods, wildcards
---
@@prompt
Finish `static int countPositive(Collection<? extends Number> numbers)` in `Main.java`: how many of the numbers are greater than zero. It must accept a `List<Integer>` and a `List<Double>` alike — the `? extends Number` in the signature is what allows that, as in the `sum` example.
You'll need wildcards ? extends and ? super and `doubleValue` (see *PECS* and *`? extends T` — read from it*).
@@checks
integers: works for a list of Integer
doubles: works for a list of Double
@@hint
You can read each element as a `Number`.
@@hint
`n.doubleValue()` turns any `Number` into a `double` to compare with 0.
@@hint
`for (Number n : numbers) if (n.doubleValue() > 0) count++;`
@@explanation
`? extends Number` means "a collection of some kind of Number": you can safely read elements as `Number`, which is all this method needs.
