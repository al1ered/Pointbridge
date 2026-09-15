---
title: Average of any number of values
lesson: basics-methods
minutes: 6
---
@@prompt
Write `static double average(int... values)` in `Main.java`. It returns the average of all values, and `0.0` when it gets none. `average(1, 2)` is `1.5`.
@@checks
several values: the average keeps its fraction
one value: a single value is its own average
no values: calling it with nothing gives 0.0
@@hint
Inside the method, `values` is an `int[]`. Check `values.length`.
@@hint
Sum into a `long` or `double`, then divide by `values.length` — careful not to do integer division.
@@explanation
Varargs arrive as an array, so an empty call gives a zero-length array: return `0.0` before dividing. Summing into a `double` (or dividing by `(double) values.length`) keeps the fraction.
