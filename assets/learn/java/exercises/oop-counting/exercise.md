---
title: A counting list by composition
lesson: oop-composition
minutes: 8
---
@@prompt
Write `CountingList` in `CountingList.java` using **composition** (a `List<String>` field, not `extends`):

- `void add(String item)` and `void addAll(Collection<String> items)`.
- `String get(int index)` and `int size()`.
- `boolean remove(String item)` — removes one occurrence; returns whether something was removed.
- `int addedCount()` — how many items were **ever added**, counting each item once no matter which method added it. Removing doesn't lower it.
@@checks
add and get: items are stored in order
addAll counts each item once: addAll adds and counts every element exactly once
remove keeps the history: removing lowers size but not addedCount
@@hint
Keep a private `List<String>` and a private `int` counter.
@@hint
In `addAll`, add `items.size()` to the counter once — don't also call your own `add` for each item, or count twice.
@@explanation
With composition the counting depends only on the calls this class makes, so there's no hidden double counting from inherited methods calling each other. The class also exposes only the operations it supports.
