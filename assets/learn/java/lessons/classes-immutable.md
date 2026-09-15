---
title: Immutability and defensive copies
minutes: 13
exercises: classes-copy-tags, classes-waypoint
teaches: collections-basics, immutability
---
An **immutable** object can't change after it's built. That removes a whole class of bugs: you can share it between threads, use it as a map key, and cache it, and nobody can change it behind your back.

### Lists, sets and maps in one minute
You'll meet these three all over the course; unit 6 goes deeper. Import them from `java.util`. The type in angle brackets says what they hold, and it must be an object type, so a list of numbers is `List<Integer>`, not `List<int>`.

```java
List<String> tags = new ArrayList<>();      // a growable, ordered list
tags.add("home");
tags.addAll(List.of("safe", "base"));        // List.of makes a fixed list
String first = tags.get(0);                  // "home"
int count = tags.size();                     // 3
boolean has = tags.contains("safe");         // true
tags.remove("base");
boolean none = tags.isEmpty();               // false
for (String tag : tags) System.out.println(tag);

Set<String> seen = new HashSet<>();          // no duplicates, no order
seen.add("Steve");
boolean again = seen.add("Steve");           // false: already there

Map<String, Integer> kills = new HashMap<>(); // keys to values
kills.put("Steve", 3);
int steve = kills.get("Steve");              // 3
int alex = kills.getOrDefault("Alex", 0);    // 0 when the key is missing
boolean known = kills.containsKey("Alex");   // false
```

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
