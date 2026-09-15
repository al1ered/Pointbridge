---
title: Arrays
minutes: 14
exercises: basics-last-slot, basics-inventory, basics-ore-grid
teaches: arrays, arrays-2d, arrays-util
---
An array is a fixed-size row of values of one type. Its size is set when you create it and never changes.

```java
int[] slots = new int[36];             // all 0
String[] names = {"Steve", "Alex"};    // size 2
char[][] grid = new char[16][16];      // 16 rows of 16 chars
int size = slots.length;               // a field, no parentheses
```

New arrays hold **default values**: `0` for numbers, `false` for booleans, the zero character for chars and `null` for objects. Reading index `slots.length` or `-1` throws `ArrayIndexOutOfBoundsException`.

### Looping
Use the enhanced for when you only need values, and a counting loop when you need the index or want to change elements.

```java
int total = 0;
for (int count : slots) total += count;

for (int i = 0; i < slots.length; i++) {
    if (slots[i] < 0) slots[i] = 0;
}
```

### 2D arrays are arrays of arrays
`grid[y][x]` reads row `y`, column `x`. Rows don't have to be the same length ("jagged"), so loop with `grid[y].length` for the inner bound.

### java.util.Arrays
`Arrays.toString(a)` prints an array (plain `println(a)` prints a type and hash), `Arrays.fill`, `Arrays.sort`, `Arrays.copyOf` (to "resize" by copying) and `Arrays.equals` for comparing contents.

:::quiz arrays-print
What does `System.out.println(new int[]{1, 2})` print?
- [ ] `[1, 2]`
- [x] Something like `[I@1b6d3586`
- [ ] `1 2`
> Arrays don't override `toString`, so you get the type code and hash. Use `Arrays.toString`.
:::
