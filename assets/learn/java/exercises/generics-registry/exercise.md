---
title: A type-safe registry
lesson: generics-erasure
minutes: 12
needs: access-modifiers, boolean-logic, class-tokens, classes-objects, collections-basics, final-fields, generic-methods, new-objects, primitive-types, ternary, unknown-wildcard
---
@@prompt
Write `TypedRegistry` in `TypedRegistry.java` that stores one value per type:

- `<T> void put(Class<T> type, T value)` — replaces any previous value for that type.
- `<T> T get(Class<T> type)` — the value for that type, or `null` if none.
- `<T> T getOrDefault(Class<T> type, T fallback)`.
- `boolean has(Class<?> type)`.

`get(Integer.class)` must return an `Integer` without the caller casting.

You'll need `containsKey` (see *Lists, sets and maps in one minute* in *Immutability and defensive copies*).
@@checks
put and get: values come back typed
separate types: each type has its own slot
missing types: get gives null and getOrDefault gives the fallback
replacing: putting the same type again replaces the value
@@hint
Store values in a `Map<Class<?>, Object>`.
@@hint
Use `type.cast(value)` in `get` to turn the stored `Object` back into `T` safely.
@@explanation
The `Class<T>` parameter carries the type into runtime, where erasure removed it. `type.cast` performs a checked cast, so the registry stays type-safe without unchecked warnings.
