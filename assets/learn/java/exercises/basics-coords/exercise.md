---
title: Format coordinates
lesson: basics-strings
minutes: 6
needs: primitive-types, println, program-structure, static-methods, string-format
---
@@prompt
Write `static String formatCoords(double x, double y, double z)` in `Main.java`. It returns text like `X: 12.5 Y: 64.0 Z: -3.2`: each value with **exactly one digit after the dot**, separated by single spaces.

You'll need formatting text with %d, %s and %.1f and `formatted` (see *Everyday methods*).
@@checks
values and rounding: the three values are rounded to one decimal place, signs kept
one decimal each [format]: every value is shown with exactly one digit after the dot
exact layout [format]: the text reads exactly X: 12.5 Y: 64.0 Z: 3.0
@@hint
`String.format` (or `"...".formatted(...)`) with `%.1f` prints one decimal.
@@hint
`"X: %.1f Y: %.1f Z: %.1f".formatted(x, y, z)` is the whole method.
@@explanation
`%.1f` formats a floating-point number with one decimal place and rounds the rest. Building the string with `+` and `Math.round(v * 10) / 10.0` also works for most values, but only the format pattern guarantees a trailing `.0` for whole numbers.
