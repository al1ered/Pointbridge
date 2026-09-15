---
title: A name or a fallback
lesson: errors-optional
minutes: 5
needs: lambda-basics, optional, primitive-types, program-structure, static-methods
---
@@prompt
Finish two small methods in `Main.java` using `Optional`:

- `static String nameOrUnknown(Optional<String> name)` — the name, or `"unknown"` when it's empty.
- `static int lengthOrZero(Optional<String> text)` — the text's length, or `0` when it's empty.
You'll need optional.
@@checks
name or unknown: empty gives unknown
length or zero: map then orElse
@@hint
Never call `get()` without checking; `Optional` has methods for defaults.
@@hint
`orElse(value)` gives a fallback; `map` transforms what's inside first.
@@hint
`return name.orElse("unknown");` and `return text.map(String::length).orElse(0);`
@@explanation
`orElse` supplies the value to use when the `Optional` is empty, and `map` transforms the value only when one is present, so neither method needs an `if`.
