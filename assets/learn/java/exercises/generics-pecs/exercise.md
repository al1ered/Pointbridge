---
title: Copy and sum with wildcards
lesson: generics-wildcards
minutes: 12
needs: collections-basics, compound-assignment, for-each, for-loop, generic-methods, primitive-types, program-structure, static-methods, wildcards
---
@@prompt
In `Main.java` write:

- `static double sum(Collection<? extends Number> numbers)` — the sum as a `double`.
- `static <T> int copyInto(List<? super T> target, List<? extends T> source)` — appends every item of `source` to `target` and returns how many were copied.
- `static <T> void fill(List<? super T> target, T value, int times)` — appends `value` `times` times.

The checks call them with lists of different element types, so the wildcards matter.

You'll need writing generic methods and `add` (see *A generic method* in *Generic classes and methods* and *PECS*).
@@checks
sum of any numbers: integers, doubles and a mix all sum
copy into a wider list: integers copy into a list of numbers
fill a list: fill adds the value repeatedly, also into a list of objects
@@hint
Read numbers with `n.doubleValue()`.
@@hint
The signatures in the task are already PECS: loop over `source` as `T` and `add` into `target`.
@@hint
`for (Number n : numbers) total += n.doubleValue();`, `for (T item : source) target.add(item); return source.size();` and `for (int i = 0; i < times; i++) target.add(value);`
@@explanation
`sum` only reads, so `? extends Number` accepts any numeric list. `copyInto` reads from one list and writes into the other, so each parameter gets the wildcard that matches its role, letting a `List<Integer>` flow into a `List<Number>`.
