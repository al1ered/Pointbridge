---
title: Generic classes and methods
minutes: 13
exercises: generics-box, generics-setting, generics-pair
teaches: generic-classes, generic-methods
---
Generics let one class work with many types **without casts** and with the compiler checking every use. `List<String>` only accepts strings, and `get` returns a `String`.

### A generic class

```java
public class Setting<T> {
    private final String name;
    private final T defaultValue;
    private T value;

    public Setting(String name, T defaultValue) {
        this.name = name;
        this.defaultValue = defaultValue;
        this.value = defaultValue;
    }

    public T get() { return value; }
    public void set(T value) { this.value = value; }
    public void reset() { value = defaultValue; }
}

Setting<Double> range = new Setting<>("Range", 4.0);   // the <> infers Double
double r = range.get();                                // no cast
```

`T` is a **type parameter**. Each use picks a type argument: `Setting<Boolean>`, `Setting<String>`.

### A generic method
A method can declare its own type parameters before the return type:

```java
static <A, B> Pair<B, A> swap(Pair<A, B> pair) {
    return new Pair<>(pair.second(), pair.first());
}
```

### Type arguments must be objects
`List<int>` doesn't exist; use `List<Integer>`. The wrapper types box and unbox automatically — convenient, but each box is an allocation (unit 10 comes back to this).

:::modding
nilmod-style settings are a perfect generic: one `Setting<T>` class serves booleans, numbers, modes and colours, and the ClickGui can read `get()` without knowing the type up front.
:::

:::quiz generics-cast
Why is `List<String> names` better than a raw `List` holding strings?
- [x] The compiler rejects adding a non-String and `get` returns `String` without a cast
- [ ] It uses less memory
- [ ] Raw lists can't hold strings
> Generics move type errors from runtime `ClassCastException`s to compile errors.
:::
