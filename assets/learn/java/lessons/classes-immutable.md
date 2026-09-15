---
title: Immutability and defensive copies
minutes: 9
exercises: classes-waypoint
---
An **immutable** object can't change after it's built. That removes a whole class of bugs: you can share it between threads, use it as a map key, and cache it, and nobody can change it behind your back.

### The recipe
1. Make the class `final` (or give it only private constructors).
2. Make every field `private final`.
3. Don't provide setters; return a new object for "changes" (`withName`).
4. **Copy mutable inputs and outputs.**

Step 4 is the one people miss:

```java
public final class Waypoint {
    private final String name;
    private final List<String> tags;

    public Waypoint(String name, List<String> tags) {
        this.name = name;
        this.tags = List.copyOf(tags);    // the caller's list can change later — ours can't
    }

    public List<String> tags() { return tags; }   // List.copyOf is already unmodifiable

    public Waypoint withName(String newName) { return new Waypoint(newName, tags); }
}
```

Without the copy, a caller who keeps the original list and later calls `list.add("x")` would change your "immutable" waypoint.

`List.copyOf`, `Set.copyOf` and `Map.copyOf` make unmodifiable copies (and reject `null` elements). `Collections.unmodifiableList(list)` only wraps — changes to the underlying list still show through.

:::quiz immutable-copy
A constructor stores `this.tags = tags;` from a parameter. What can go wrong?
- [ ] Nothing, the field is `final`
- [x] The caller can still add to that list and change the object
- [ ] The list gets copied twice
> `final` only stops the field pointing somewhere else; the list it points to can still be changed by whoever else holds it.
:::
