---
title: A bounded object pool
lesson: perf-pooling
minutes: 15
needs: access-modifiers, boolean-logic, classes-objects, compound-assignment, final-fields, functional-interfaces, generic-classes, if-else, new-objects, primitive-types, special-collections, this-keyword
---
@@prompt
Write `Pool<T>` in `Pool.java`:

- `Pool(Supplier<T> factory, Consumer<T> reset, int maxKept)`.
- `T borrow()` — reuses a kept object if there is one, otherwise creates one with `factory`.
- `void release(T object)` — runs `reset` on it, then keeps it **only if** fewer than `maxKept` are kept; otherwise lets it go.
- `int created()` — how many objects `factory` has made.
- `int kept()` — how many objects are waiting in the pool.

You'll need `accept` (see *Handing an object to a caller*).
@@checks
reuses objects: borrowing after a release gives the same object back
creates when empty: an empty pool uses the factory
resets on release: released objects are reset before reuse
bounded: the pool keeps at most maxKept objects
@@hint
Keep released objects in an `ArrayDeque<T>`.
@@hint
`borrow` is `kept.isEmpty() ? create() : kept.pop()`; `release` calls `reset.accept(object)` first.
@@explanation
A deque of idle objects makes borrow and release O(1). Resetting in `release` guarantees clean objects, and the cap stops a burst of borrowing from pinning memory forever. The creation counter shows whether the pool is actually saving allocations.
