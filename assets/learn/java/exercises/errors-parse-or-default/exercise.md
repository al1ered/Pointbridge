---
title: Parse or fall back
lesson: errors-basics
minutes: 5
needs: parse-numbers, primitive-types, program-structure, static-methods, string-methods, try-catch-basics
---
@@prompt
Finish `static int parseOrDefault(String text, int fallback)` in `Main.java`: return the number in `text` (ignoring surrounding spaces), or `fallback` when it isn't a whole number. Catch only `NumberFormatException` (see *catch narrowly*).
@@checks
valid numbers: numbers, with or without spaces, parse
invalid text: text that isn't a number gives the fallback
@@hint
`Integer.parseInt` throws when the text isn't a number.
@@hint
Wrap the parse in `try`, and `catch (NumberFormatException e)`.
@@hint
`try { return Integer.parseInt(text.strip()); } catch (NumberFormatException e) { return fallback; }`
@@explanation
Catching exactly `NumberFormatException` handles bad input without hiding other bugs, such as a `NullPointerException` from a caller passing `null`.
