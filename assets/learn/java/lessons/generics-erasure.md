---
title: Type erasure and its consequences
minutes: 13
exercises: generics-first-of-type, generics-registry, generics-stack
teaches: class-tokens
---
Generics exist at **compile time**. The compiler checks your types, inserts casts, and then **erases** the type arguments: at runtime a `List<String>` and a `List<Integer>` are the same class, `ArrayList`.

### What you can't do because of erasure
- `new T()` or `new T[10]` — the runtime doesn't know what `T` is.
- `obj instanceof List<String>` — only `instanceof List<?>` is allowed.
- Overload `void f(List<String>)` and `void f(List<Integer>)` — they erase to the same signature.
- `T.class` doesn't exist.

### Class tokens
When you need the type at runtime, pass it in explicitly as a `Class<T>`:

```java
public class TypedRegistry {
    private final Map<Class<?>, Object> values = new HashMap<>();

    public <T> void put(Class<T> type, T value) { values.put(type, value); }

    public <T> T get(Class<T> type) {
        return type.cast(values.get(type));    // a checked cast, no warning
    }
}
```

`type.cast` throws a clear `ClassCastException` if something wrong got in, instead of a confusing one later. Its partner `type.isInstance(obj)` is the runtime version of `obj instanceof T`, which you can't write because `T` is erased.

### Arrays of a generic type
Generic collections back onto `Object[]` internally and cast on the way out. Writing your own generic container, you do the same: store `Object[]`, cast to `T` in `get`, and keep that cast in one place.

:::modding
Mixin and Fabric APIs often ask for a `Class<T>` argument (for example to look up a component or an event type) — that's a class token working around erasure.
:::

:::quiz erasure
Which of these compiles?
- [ ] `if (list instanceof List<String>) { ... }`
- [ ] `T[] items = new T[16];`
- [x] `@SuppressWarnings("unchecked") T[] items = (T[]) new Object[16];`
> Type arguments don't exist at runtime, so you can't test for them or create arrays of them. An `Object[]` with a cast is the standard workaround.
:::
