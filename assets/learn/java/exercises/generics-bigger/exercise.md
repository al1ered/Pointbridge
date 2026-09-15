---
title: The bigger of two
lesson: generics-bounds
minutes: 5
needs: boolean-logic, bounded-generics, comparable, program-structure, static-methods, ternary
---
@@prompt
Finish `static <T extends Comparable<T>> T bigger(T a, T b)` in `Main.java`: return whichever is larger by `compareTo`, and `a` when they're equal. It should work for numbers and for text alike.
You'll need bounded type parameters, comparable and compareTo and `compareTo` (see *The flexible version*).
@@checks
numbers: bigger(3, 9) is 9
text: strings compare alphabetically
ties: equal values give the first argument
@@hint
The bound `T extends Comparable<T>` is what lets you call `compareTo` on `T`.
@@hint
`a.compareTo(b)` is negative when `a` is smaller, zero when equal, positive when larger.
@@hint
`return a.compareTo(b) >= 0 ? a : b;`
@@explanation
Without the bound, `T` could be any type and `compareTo` wouldn't exist. `T extends Comparable<T>` promises it does, so one method serves `Integer`, `String` and any comparable class.
