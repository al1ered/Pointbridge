---
title: Length of text, if it is text
lesson: modern-patterns
minutes: 5
needs: if-else, instanceof-pattern, primitive-types, program-structure, static-methods
---
@@prompt
Finish `static int textLength(Object value)` in `Main.java`: when `value` is a `String`, return its length; for anything else (including `null`), return `-1`. Use `instanceof` with a binding, as in the first example of this lesson.
@@checks
strings: a String gives its length
everything else: numbers and null give -1
@@hint
You need to check the type and then use the value as a `String`.
@@hint
`value instanceof String s` checks and gives you `s` in one step.
@@hint
`return value instanceof String s ? s.length() : -1;`
@@explanation
`instanceof String s` is true only for strings (never for `null`), and inside that branch `s` is already a `String`, so there's no cast.
