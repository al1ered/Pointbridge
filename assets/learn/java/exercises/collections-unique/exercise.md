---
title: Unique in first-seen order
lesson: collections-lists
minutes: 10
needs: collections-basics, for-each, if-else, new-objects, program-structure, static-methods, string-case
---
@@prompt
Write `static List<String> uniqueInOrder(List<String> items)` in `Main.java`. It returns a new list without duplicates, keeping the **first** occurrence of each item in its original position order. Comparison ignores letter case, and the returned item is the first spelling seen: `["Sword", "bow", "sword", "BOW"]` gives `["Sword", "bow"]`.

You'll need `Locale.ROOT` (see *Comparing text* in *Conditions, switch and loops*).
@@checks
removes duplicates: repeated items appear once
keeps first order: items stay in the order first seen
ignores case: different spellings count as the same item and keep the first spelling
@@hint
Keep a `Set<String>` of lower-cased items you've already seen.
@@hint
`seen.add(item.toLowerCase())` returns `false` when it was already there — use that to decide whether to add the item to the result.
@@explanation
A set gives fast "seen before?" checks, and adding to the result only on first sight keeps the original order and spelling. Lower-casing the key makes the comparison case-insensitive while the output keeps the real text.
