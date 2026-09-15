---
title: Methods, parameters and overloading
minutes: 11
exercises: basics-overload, basics-distance, basics-average
teaches: overloading, pass-by-value, varargs
---
A method is a named piece of work with **parameters** in and a **return value** out. `static` methods belong to the class; you call them as `Main.clamp(...)` or just `clamp(...)` from inside the class.

### Java passes copies
Every argument is passed **by value**. For primitives that's a copy of the number, so a method can't change your variable. For objects it's a copy of the *reference*: the method can change the object's fields, but reassigning the parameter doesn't affect the caller.

```java
static void grow(int size) { size = size * 2; }        // caller's int unchanged
static void grow(StringBuilder sb) { sb.append("!"); } // caller sees the "!"
```

### Overloading
Several methods can share a name if their **parameter lists differ**. The compiler picks the best match at compile time. Return type alone can't distinguish overloads.

```java
static double distance(double x1, double z1, double x2, double z2) { ... }
static double distance(double x1, double y1, double z1, double x2, double y2, double z2) { ... }
```

### Varargs
`int... values` accepts any number of `int`s, including none, and inside the method `values` is an `int[]`. Only the last parameter can be varargs.

:::quiz methods-swap
After `int a = 1, b = 2; swap(a, b);` where `swap` exchanges its two `int` parameters, what are `a` and `b`?
- [x] `a` is 1 and `b` is 2
- [ ] `a` is 2 and `b` is 1
- [ ] It doesn't compile
> The method swapped its own copies. Java never passes variables by reference.
:::
