---
title: Average of any number of values
lesson: basics-methods
minutes: 10
needs: arrays, boolean-logic, compound-assignment, double-division, for-each, if-else, integer-division, primitive-types, println, program-structure, static-methods, varargs, widening
---
@@prompt
Write `static double average(int... values)` in `Main.java`. It returns the average of all values, and `0.0` when it gets none. `average(1, 2)` is `1.5`.

You'll need varargs parameters (see *Varargs*).
@@checks
several values: the average keeps its fraction
one value: a single value is its own average
no values: calling it with nothing gives 0.0
@@hint
Inside the method, `values` is an `int[]`. Check `values.length`.
@@hint
Sum into a `long` or `double`, then divide by `values.length` — careful not to do integer division.
@@hint
`if (values.length == 0) return 0.0; long sum = 0; for (int v : values) sum += v; return (double) sum / values.length;`
@@explanation
Varargs arrive as an array, so an empty call gives a zero-length array: return `0.0` before dividing. Summing into a `double` (or dividing by `(double) values.length`) keeps the fraction.
