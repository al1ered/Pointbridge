---
title: Describe anything
lesson: modern-patterns
minutes: 12
needs: collections-basics, pattern-guards, program-structure, static-methods, string-concat, string-methods, switch-expression, switch-patterns, unknown-wildcard
---
@@prompt
Write `static String describe(Object value)` in `Main.java` using a pattern-matching `switch` with guards:

- `null` → `nothing`
- a negative `Integer` → `negative number`
- any other `Integer` → `number 7` (with its value)
- a blank `String` → `blank text`
- any other `String` → `text of 5 characters` (its length)
- a `java.util.List` → `list of 3` (its size)
- anything else → `something else`

You'll need guards with when and case null, List<?> and other unknown type arguments and `size` (see *Switch patterns and guards*).
@@checks
null: null is nothing
integers: negative and other integers are told apart
strings: blank and other strings are told apart
lists: lists report their size
anything else: other types fall through
@@hint
`case null ->` must be its own case; `case Integer n when n < 0 ->` goes before `case Integer n ->`.
@@hint
For lists use `case java.util.List<?> list -> "list of " + list.size();`.
@@explanation
Guards (`when`) refine a type pattern, and order matters: specific cases before general ones. `case null` keeps the switch from throwing a `NullPointerException`.
