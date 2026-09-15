---
title: A growable int list
lesson: perf-boxing
minutes: 15
needs: access-modifiers, arrays, arrays-util, boolean-logic, classes-objects, compound-assignment, constructor-chaining, for-loop, if-else, math-helpers, new-objects, primitive-types, string-concat, throw-illegal-argument
---
@@prompt
Write `IntList` in `IntList.java`, a list of `int`s backed by an `int[]` (no boxing):

- `IntList()` (room for 10) and `IntList(int capacity)`.
- `void add(int value)` — doubles the array when full.
- `int get(int index)` — throws `IndexOutOfBoundsException` outside `0..size-1`.
- `int size()`, `long sum()`, `int[] toArray()` (a copy of exactly `size` elements).

Adding values when there's room must **not allocate**.

You'll need calling another constructor with this(...) (see *Several constructors* in *Classes, fields and constructors*).
@@checks
add and get: values are stored in order
grows: many values fit
bounds: invalid indexes throw
sum and array: sum and toArray reflect the contents
no boxing [structure]: adding with room allocates practically nothing
@@hint
Fields: `int[] data` and `int size`. `Arrays.copyOf(data, data.length * 2)` grows it; handle a capacity of `0`.
@@hint
`get` must check `index < 0 || index >= size`, not just the array length.
@@explanation
An `int[]` plus a size is the whole trick: amortised O(1) appends, no boxes, contiguous memory. Checking against `size` rather than `data.length` keeps unused capacity invisible.
