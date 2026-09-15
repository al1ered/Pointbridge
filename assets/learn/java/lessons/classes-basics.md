---
title: Classes, fields and constructors
minutes: 13
exercises: classes-point, classes-vec3, classes-cooldown
teaches: access-modifiers, classes-objects, constructor-chaining, final-fields, this-keyword
---
A **class** describes a kind of object: its state (fields) and what it can do (methods). A **constructor** runs when you write `new` and should leave the object fully set up.

```java
public class Vec3 {
    final double x, y, z;            // final: set once, in the constructor

    Vec3(double x, double y, double z) {
        this.x = x;                  // this.x is the field, x is the parameter
        this.y = y;
        this.z = z;
    }

    double length() {
        return Math.sqrt(x * x + y * y + z * z);
    }
}
```

`private` means only code inside this class can read or change the field; `public` means any class can. The next lesson shows why hiding fields matters.

### Instance methods use `this`
Inside an instance method, fields refer to *this* object. `this.x` and plain `x` mean the same thing unless a parameter or local shadows the field — which is exactly why constructors write `this.x = x`.

### Methods that return new objects
When an operation shouldn't change the original, return a new object. `a.add(b)` giving a fresh `Vec3` means code holding `a` never sees surprise changes.

```java
Vec3 add(Vec3 other) {
    return new Vec3(x + other.x, y + other.y, z + other.z);
}
```

### Several constructors
Constructors can be overloaded, and one can call another with `this(...)` as its first statement, so the real work lives in one place.

```java
Cooldown() { this(20); }             // default: one second
Cooldown(int ticks) { this.ticks = ticks; }
```

:::modding
Minecraft's own `Vec3d` works exactly like this: `add`, `multiply` and `normalize` return new vectors. That's why `pos.add(1, 0, 0)` on its own line does nothing — the result is thrown away.
:::

:::quiz classes-discard
`Vec3 v = new Vec3(1, 2, 3); v.add(new Vec3(1, 1, 1));` — what is `v.x` afterwards, if `add` returns a new vector?
- [x] 1.0
- [ ] 2.0
- [ ] It doesn't compile
> `add` builds a new `Vec3` and the call throws it away. `v` still points at the original.
:::
