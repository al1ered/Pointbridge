---
title: Count blocks in a grid
lesson: basics-arrays
minutes: 12
needs: arrays, arrays-2d, boolean-logic, chars, compound-assignment, for-loop, if-else, primitive-types, println, program-structure, static-methods
---
@@prompt
A slice of the world is a `char[][] grid` where `grid[y][x]` is a block letter (`'d'` for diamond, `'s'` for stone and so on). Rows can have **different lengths**. Write `static int countBlocks(char[][] grid, char block)` in `Main.java` that returns how many cells hold `block`.

You'll need char values in single quotes and 2D arrays (see *Literals and `var`* in *Types, numbers and conversions* and *2D arrays are arrays of arrays*).
@@checks
counts matches: every matching cell is counted once
jagged rows: rows of different lengths are fully scanned
nothing found: returns 0 when the block isn't there
@@hint
Loop over the rows, then over the cells of each row.
@@hint
Use `grid[y].length` for the inner loop so short and long rows both work.
@@explanation
A nested loop visits every cell. Using each row's own length handles jagged arrays; an enhanced for (`for (char[] row : grid) for (char c : row)`) does the same with less indexing.
