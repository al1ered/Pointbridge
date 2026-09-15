---
title: equals, hashCode and toString
minutes: 14
exercises: classes-level-equals, classes-blockpos, classes-equality-fix
teaches: equals-hashcode, instanceof-pattern, objects-helpers, override
---
Every class inherits `equals`, `hashCode` and `toString` from `Object`. The defaults compare **identity** (same object) and print a type name with a hash. For value-like classes you override them.

### The contract
- `a.equals(b)` must be symmetric, transitive and consistent, and `a.equals(null)` is `false`.
- **Equal objects must have equal hash codes.** Break this and `HashSet` and `HashMap` silently lose your objects.

```java
@Override
public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof BlockPos other)) return false;
    return x == other.x && y == other.y && z == other.z;
}

@Override
public int hashCode() {
    return Objects.hash(x, y, z);
}
```

Use `Objects.equals(a, b)` for fields that may be `null`, `Double.compare(a, b) == 0` for doubles, and include exactly the fields that `equals` compares in `hashCode`.

### Why the hash matters
A `HashSet` first looks in the bucket for the object's hash code and only then calls `equals`. Two "equal" positions with different hash codes land in different buckets, so `contains` says no.

### toString is for humans
Override `toString` to show what matters when you print or debug: `BlockPos(1, 64, -3)`. Logs and exception messages become readable for free.

:::tip
A `record` (next unit) writes all three for you. Knowing the contract still matters: you'll meet plenty of classes that got it wrong.
:::

:::quiz eq-hash
A class overrides `equals` but not `hashCode`. What goes wrong?
- [ ] It doesn't compile
- [x] Equal objects can end up as separate entries in a `HashSet`
- [ ] `equals` stops being called
> Hash-based collections use `hashCode` to pick a bucket before calling `equals`. Different hashes mean `equals` is never consulted.
:::
