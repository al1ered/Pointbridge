---
title: A copy nobody can change
lesson: classes-immutable
minutes: 5
needs: collections-basics, immutability, program-structure, static-methods
---
@@prompt
Finish `static List<String> frozenCopy(List<String> names)` in `Main.java`. It returns a copy that:

- doesn't change when the caller changes their original list later, and
- can't be changed itself.

You'll need `List.copyOf` (see *The recipe*).
@@checks
same names: the copy holds the same names in the same order
independent of the original: adding to the original doesn't change the copy
can't be changed: adding to the copy throws
@@hint
Returning `names` itself shares the caller's list.
@@hint
`List.copyOf` makes an unmodifiable copy in one call.
@@hint
`return List.copyOf(names);`
@@explanation
`List.copyOf` copies the elements into a new unmodifiable list, so later changes to the original don't show through, and `add` on the copy throws `UnsupportedOperationException`.
