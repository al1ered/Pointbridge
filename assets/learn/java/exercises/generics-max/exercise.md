---
title: The biggest of anything comparable
lesson: generics-bounds
minutes: 12
needs: bounded-generics, collections-basics, comparable, comparable-super, compound-assignment, for-each, for-loop, if-else, new-objects, primitive-types, program-structure, static-methods, throw-illegal-argument
---
@@prompt
Write `static <T extends Comparable<? super T>> T max(List<T> items)` in `Main.java`. It returns the largest item. An empty list throws `IllegalArgumentException`. Ties return any of the equal items.

Also write `static <T extends Comparable<? super T>> boolean isSorted(List<T> items)` — `true` when every item is less than or equal to the next.

You'll need Comparable<? super T>, `get` and `isEmpty` (see *The flexible version* and *Lists, sets and maps in one minute* in *Immutability and defensive copies*).
@@checks
max of numbers: finds the largest integer
max of strings: works with any Comparable type
empty list: an empty list throws IllegalArgumentException
is sorted: detects ascending order, including equal neighbours
@@hint
Start from `items.get(0)` and replace it whenever `item.compareTo(best) > 0`.
@@hint
`isSorted` compares each item with the next: `items.get(i).compareTo(items.get(i + 1)) > 0` means not sorted.
@@explanation
The bound makes `compareTo` available on `T`, so one method serves integers, strings, and your own comparable classes. `? super T` also allows types that inherited their `Comparable` from a parent.
