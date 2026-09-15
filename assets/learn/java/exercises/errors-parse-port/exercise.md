---
title: Parse a port number
lesson: errors-basics
minutes: 12
needs: boolean-logic, if-else, new-objects, parse-numbers, primitive-types, program-structure, static-methods, string-concat, string-methods, throw-illegal-argument, try-catch-basics
---
@@prompt
Write `static int parsePort(String text)` in `Main.java`:

- Surrounding whitespace is ignored.
- The result must be a whole number from `1` to `65535`.
- Anything else throws `IllegalArgumentException` whose **message contains the original text**.
- When the text isn't a number at all, the `IllegalArgumentException`'s **cause** is the `NumberFormatException`.
@@checks
valid ports: numbers in range parse, with spaces trimmed
out of range: 0, 65536 and negative ports are rejected
not a number: bad text throws IllegalArgumentException caused by NumberFormatException
message names the input [format]: the exception message contains the original text
@@hint
Wrap only `Integer.parseInt(text.strip())` in `try`/`catch (NumberFormatException e)`.
@@hint
`throw new IllegalArgumentException("Not a port: \"" + text + "\"", e);` keeps the text and the cause.
@@explanation
Parsing failures and range failures both become `IllegalArgumentException`, so callers handle one type. Keeping the `NumberFormatException` as the cause preserves the low-level detail without leaking it as the API's exception type.
