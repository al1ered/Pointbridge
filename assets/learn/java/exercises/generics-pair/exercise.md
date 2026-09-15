---
title: A generic pair
lesson: generics-classes
minutes: 12
needs: access-modifiers, generic-classes, new-objects, records, static-methods
---
@@prompt
Write `Pair<A, B>` in `Pair.java` — an immutable holder of two values of possibly different types:

- `Pair(A first, B second)`, `A first()`, `B second()`.
- `Pair<B, A> swap()` — a new pair with the values the other way round.
- `static <A, B> Pair<A, B> of(A first, B second)`.
- `equals` and `hashCode` so pairs with equal values are equal.

(A `record Pair<A, B>(A first, B second)` is a perfectly good way to write it.)
@@checks
holds two values: first and second return the values with their types
swap: swap returns a new pair the other way round
factory: of creates a pair
compares by value: equal values make equal pairs with equal hash codes
@@hint
Records can be generic: `public record Pair<A, B>(A first, B second) { ... }` gives accessors, `equals` and `hashCode`.
@@hint
`swap` returns `new Pair<>(second, first)`; the compiler infers `Pair<B, A>`.
@@explanation
Two type parameters let each side keep its own type. A record supplies the value semantics, and the generic `swap` and `of` show how methods declare and infer type parameters.
