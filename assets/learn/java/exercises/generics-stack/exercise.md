---
title: A generic stack on an array
lesson: generics-erasure
minutes: 12
needs: access-modifiers, arrays, arrays-util, boolean-logic, classes-objects, compound-assignment, generic-classes, if-else, new-objects, primitive-types, throw-illegal-argument
---
@@prompt
Write `ArrayStack<T>` in `ArrayStack.java`, a stack backed by an **array** that grows when full:

- `void push(T item)`, `T pop()`, `T peek()`, `int size()`, `boolean isEmpty()`.
- `pop()` and `peek()` on an empty stack throw `java.util.NoSuchElementException`.
- Start with room for 4 items and double the array when it's full.

Don't use a `List` inside — the point is working with `Object[]` and a cast.

You'll need java.util.Arrays helpers and `Arrays.copyOf` (see *java.util.Arrays* in *Arrays*).
@@checks
push and pop: items come back last in, first out
peek doesn't remove: peek returns the top without removing it
grows past the start size: hundreds of items fit
empty stack: pop and peek throw NoSuchElementException on an empty stack
@@hint
Keep `Object[] items = new Object[4];` and an `int size`.
@@hint
`pop()` returns `(T) items[--size]` (add `@SuppressWarnings("unchecked")`). Set the slot to `null` so the stack doesn't keep objects alive. `Arrays.copyOf(items, items.length * 2)` grows it.
@@explanation
Erasure means you can't create a `T[]`, so the stack stores `Object[]` and casts in one place. Clearing popped slots matters: otherwise the array still references popped objects and the garbage collector can't free them.
