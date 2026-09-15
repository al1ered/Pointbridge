---
title: A backpack that has a list
lesson: oop-composition
minutes: 5
needs: access-modifiers, classes-objects, collections-basics, final-fields, new-objects, primitive-types, string-methods
---
@@prompt
Finish `Backpack.java` using **composition**: it keeps a private `List<String>` and passes the work on to it.

- `void add(String item)` puts an item in.
- `int size()` says how many items there are.
- `boolean has(String item)` says whether the item is inside.
You'll need `contains` (see *Everyday methods* in *Strings and StringBuilder*).
@@checks
adding and counting: size follows the items added
finding items: has finds added items and nothing else
@@hint
Don't extend `ArrayList`: use the `items` field you already have.
@@hint
Each method is one line that calls a list method (see *Lists, sets and maps in one minute*).
@@hint
`items.add(item);`, `return items.size();` and `return items.contains(item);`
@@explanation
The backpack *has* a list instead of *being* one, so it exposes only the three operations it wants and can change how it stores items later without breaking callers.
