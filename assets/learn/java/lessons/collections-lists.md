---
title: Lists and changing them safely
minutes: 13
exercises: collections-remove-short, collections-remove-dead, collections-unique
teaches: lambda-basics, list-api
---
`ArrayList` is the default list: fast random access and fast appends. `LinkedList` is almost never faster in practice (poor memory locality), so reach for `ArrayList` unless you have measured otherwise. `ArrayDeque` is the right choice for queues and stacks.

### Lambdas in one minute
Collection methods often take a small piece of code as an argument. A **lambda** writes it inline: parameters, an arrow, and the result. Unit 7 covers them properly; this is enough to read them.

```java
x -> x * 2                          // one parameter: returns x * 2
(a, b) -> a + b                     // two parameters
e -> {                              // a block when you need several lines
    log(e);
    return e.isDead();
}
```

When the lambda only calls one existing method, a **method reference** names that method instead: `e -> e.isDead()` becomes `Entity::isDead`, and `(a, b) -> Integer.sum(a, b)` becomes `Integer::sum`.

### Removing while iterating
This throws `ConcurrentModificationException`:

```java
for (Entity e : entities) {
    if (e.isDead()) entities.remove(e);     // changes the list under the loop
}
```

The for-each loop uses an iterator, which notices the list changed. Three correct ways:

```java
entities.removeIf(Entity::isDead);                       // clearest

Iterator<Entity> it = entities.iterator();
while (it.hasNext()) if (it.next().isDead()) it.remove(); // manual

for (int i = entities.size() - 1; i >= 0; i--)           // backwards by index
    if (entities.get(i).isDead()) entities.remove(i);
```

### Unmodifiable lists
`List.of(...)` and `stream.toList()` return **unmodifiable** lists: `add` throws `UnsupportedOperationException`. Copy into `new ArrayList<>(list)` when you need to change it.

### Keeping order while removing duplicates
A `LinkedHashSet` remembers insertion order and ignores duplicates, which makes "unique, in the order first seen" a two-liner.

:::modding
Iterating `world.getEntities()` and removing or spawning entities inside the loop is a classic crash. Collect what to change in a separate list and apply it after the loop.
:::

:::quiz lists-cme
Why does removing from a list inside a for-each loop throw `ConcurrentModificationException`, even on one thread?
- [ ] ArrayList isn't thread-safe
- [x] The loop's hidden iterator detects the list changed without going through it
- [ ] remove() only works on LinkedList
> "Concurrent" here means "during iteration", not "on another thread". Use `removeIf` or the iterator's own `remove`.
:::
