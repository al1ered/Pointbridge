---
title: Inheritance vs composition
minutes: 13
exercises: oop-backpack, oop-counting
teaches: composition
---
Inheritance says "is a": a `Sprint` *is a* `Module`. It's powerful and it's also the tightest coupling in Java — a subclass depends on the parent's *implementation*, not just its contract.

### The classic trap
Suppose you want a list that counts how many items were ever added:

```java
class CountingList extends ArrayList<String> {
    int added;
    @Override public boolean add(String s) { added++; return super.add(s); }
    @Override public boolean addAll(Collection<? extends String> c) { added += c.size(); return super.addAll(c); }
}
```

Whether this double-counts depends on whether `ArrayList.addAll` happens to call `add` internally. That's an implementation detail that can change between JDK versions. The subclass is fragile.

### Composition: has-a
Wrap the list instead and forward only what you need:

```java
class CountingList {
    private final List<String> items = new ArrayList<>();
    private int added;

    void add(String s) { items.add(s); added++; }
    void addAll(Collection<String> c) { items.addAll(c); added += c.size(); }
    int size() { return items.size(); }
}
```

Now your counting depends only on what *you* call. You also choose exactly which operations to expose.

### A rule of thumb
Inherit when the subclass truly is a specialised version and the parent was designed for it (abstract classes, template methods). Otherwise **favour composition**: hold the other object in a field and delegate to it.

:::modding
Mixins can "inherit" from anything by editing its bytecode, which is exactly why they break when Minecraft changes. The more your code depends on another class's internals, the more updates hurt.
:::

:::quiz oop-favour
Your `CountingSet extends HashSet` overrides both `add` and `addAll`, and the count comes out doubled. What's the most robust fix?
- [ ] Stop overriding `add`
- [x] Wrap a `HashSet` in a field and forward to it
- [ ] Call `super.addAll` twice
> Removing one override just relies on a different internal detail. Composition makes your class depend only on the calls it makes itself.
:::
