---
title: The last slot
lesson: basics-arrays
minutes: 5
needs: arrays, primitive-types, println, program-structure, static-methods, string-concat
---
@@prompt
A hotbar is an `int[]` of item counts. Finish two methods in `Main.java`:

- `static int slotCount(int[] slots)` — how many slots there are.
- `static int lastSlot(int[] slots)` — the count in the **last** slot. You can assume there's at least one slot.

You'll need `slots.length` and indexing (see the first example in this lesson).
@@checks
slot count: the number of slots is the array's length
last slot: the last slot is at index length - 1
@@hint
An array knows its size. Is it a method or a field?
@@hint
`slots.length` is the size; the first index is `0`.
@@hint
`return slots[slots.length - 1];`
@@explanation
`length` is a field on every array, so no brackets. Indexes start at 0, so the last one is `length - 1`; `slots[slots.length]` would throw `ArrayIndexOutOfBoundsException`.
