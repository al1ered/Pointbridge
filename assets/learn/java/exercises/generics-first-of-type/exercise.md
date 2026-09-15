---
title: The first item of a type
lesson: generics-erasure
minutes: 5
needs: class-tokens, collections-basics, for-each, generic-methods, if-else, program-structure, static-methods, unknown-wildcard
---
@@prompt
Finish `static <T> T firstOfType(List<?> items, Class<T> type)` in `Main.java`: return the first element that is an instance of `type`, already typed as `T`, or `null` when there is none. You'll need a class token's `isInstance` and `cast` (see *Class tokens*).
@@checks
finds the first match: returns the first element of the requested type
no match: returns null when nothing matches
@@hint
Because of erasure you can't write `instanceof T`; the `Class<T>` object stands in for it.
@@hint
`type.isInstance(item)` checks, and `type.cast(item)` gives it back as a `T`.
@@hint
`for (Object item : items) if (type.isInstance(item)) return type.cast(item); return null;`
@@explanation
Generic type arguments are erased at runtime, so `T` alone can't be checked. Passing a `Class<T>` token keeps the type around: `isInstance` checks it and `cast` returns the item with the right static type.
