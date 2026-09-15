---
title: Colours through factories
lesson: classes-static
minutes: 15
needs: access-modifiers, boolean-logic, chars, classes-objects, constants, final-fields, hex-and-bits, if-else, new-objects, parse-numbers, primitive-types, static-fields, static-methods, string-concat, string-format, string-methods, this-keyword, throw-illegal-argument, try-catch-basics
---
@@prompt
Finish `Color.java`. The constructor is `private`; colours are made only by static factories:

- `static Color rgb(int r, int g, int b)` — each part must be `0..255`, otherwise throw `IllegalArgumentException`.
- `static Color fromHex(String hex)` — accepts `"#RRGGBB"` (6 hex digits after `#`, upper or lower case). Anything else throws `IllegalArgumentException`.
- `int red()`, `int green()`, `int blue()`.
- `String toHex()` — `"#RRGGBB"` in upper case.
- The constants `static final Color BLACK` and `static final Color WHITE`.

You'll need parsing text into numbers, everyday String methods, hex literals and bit operators and catching an exception with try/catch (see *Converting between numbers* in *Types, numbers and conversions*, *Everyday methods* in *Strings and StringBuilder* and *Hex and bits*).
@@checks
rgb parts: rgb stores each part
rejects out of range parts: values outside 0..255 throw
hex round trip: fromHex and toHex convert both ways
rejects bad hex: malformed text throws IllegalArgumentException
constants: BLACK and WHITE have the right parts
@@hint
Store the three parts (or one packed `int`) in private final fields.
@@hint
`Integer.parseInt(hex.substring(1), 16)` reads the hex digits; a `NumberFormatException` means the text was bad, so catch it and throw `IllegalArgumentException`.
@@hint
`"#%02X%02X%02X".formatted(r, g, b)` prints upper-case hex with two digits each.
@@explanation
Factories funnel every colour through validation, and the private constructor means no one can skip it. `fromHex` checks the shape of the text first (length and `#`) and turns parse failures into the same exception type the rest of the class uses.
