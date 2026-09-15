---
title: Inventory slots
lesson: basics-arrays
minutes: 12
needs: arrays, boolean-logic, compound-assignment, for-each, for-loop, if-else, primitive-types, println, program-structure, static-methods, string-concat
---
@@prompt
An inventory is an `int[]` where each element is the item count in that slot (`0` means empty). In `Main.java` write:

- `static int totalItems(int[] slots)` — the sum of all counts.
- `static int firstEmptySlot(int[] slots)` — the index of the first slot holding `0`, or `-1` if every slot is full.
@@checks
total items: counts in all slots are added up
empty inventory: an inventory with no slots has 0 items and no empty slot
first empty slot: returns the lowest index holding 0
no empty slot: returns -1 when every slot has items
@@hint
Both methods loop over the array once.
@@hint
For `firstEmptySlot` you need the index, so use `for (int i = 0; i < slots.length; i++)` and return as soon as you find a `0`.
@@explanation
Summing uses an accumulator; finding the first match returns from inside the loop as soon as it sees one, and returns `-1` after the loop when nothing matched. An empty array works with both without special cases.
