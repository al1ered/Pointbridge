---
title: Names in capitals
lesson: fp-streams
minutes: 5
needs: collections-basics, lambda-basics, program-structure, static-methods, streams
---
@@prompt
Finish `static List<String> upperNames(List<String> names)` in `Main.java` with a stream: turn every name into upper case and collect them into a list, keeping the order. You'll need `stream()`, `map` and `toList()` (see *Common steps*).
@@checks
upper-cases every name: each name is upper case, in order
@@hint
A stream pipeline has a source, steps and a terminal operation.
@@hint
`map` transforms each element; `toList()` collects the result.
@@hint
`return names.stream().map(String::toUpperCase).toList();`
@@explanation
`stream()` starts the pipeline, `map` applies `toUpperCase` to every element, and `toList()` gathers the results into an unmodifiable list in the same order.
