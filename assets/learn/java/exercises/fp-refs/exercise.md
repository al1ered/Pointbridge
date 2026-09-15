---
title: Tidy up with method references
lesson: fp-method-refs
minutes: 10
needs: boolean-logic, collections-basics, lambda-basics, program-structure, static-methods, streams
---
@@prompt
In `Main.java` write these three small methods (method references are a natural fit, but any correct code passes):

- `static List<Integer> lengths(List<String> words)` — the length of each word, in order.
- `static List<String> cleaned(List<String> lines)` — each line with surrounding whitespace removed, dropping lines that are empty after trimming, in order.
- `static List<Integer> parseAll(List<String> numbers)` — each text parsed as an `int`, in order.
@@checks
lengths: each word's length in order
cleaned lines: lines are trimmed and blank ones removed
parsing: every number is parsed in order
@@hint
`words.stream().map(String::length).toList()`.
@@hint
`lines.stream().map(String::strip).filter(s -> !s.isEmpty()).toList()` — `Integer::parseInt` works the same way for the third.
@@explanation
Each method is a map (and one filter) over the list. Method references name the operation directly; plain loops are just as correct and sometimes easier to debug.
