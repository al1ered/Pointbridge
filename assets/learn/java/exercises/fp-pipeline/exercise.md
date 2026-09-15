---
title: Functions as building blocks
lesson: fp-lambdas
minutes: 12
needs: collections-basics, for-each, functional-interfaces, lambda-basics, lambda-capture, new-objects, primitive-types, program-structure, static-methods
---
@@prompt
In `Main.java` write:

- `static Function<Double, Double> pipeline(List<Function<Double, Double>> steps)` — one function that applies every step in list order (the output of one is the input of the next). An empty list gives a function that returns its input.
- `static Supplier<Integer> counter(int start)` — a supplier that returns `start`, then `start + 1`, then `start + 2`, … on each call. Two counters must count independently.

You'll need capturing variables in lambdas, `andThen` and `Function.identity` (see *Capturing variables* and *Combining*).
@@checks
steps run in order: the pipeline applies steps first to last
empty pipeline: no steps returns the input unchanged
counter counts up: each call returns the next number
counters are independent: two counters don't share state
@@hint
Start from `Function.identity()` and use `andThen` for each step.
@@hint
A lambda can't change a captured local `int`, but it can change what's inside an `AtomicInteger` (or an `int[]` of size 1) created inside `counter`.
@@hint
`Function<Double, Double> result = Function.identity(); for (Function<Double, Double> step : steps) result = result.andThen(step); return result;` and `AtomicInteger next = new AtomicInteger(start); return next::getAndIncrement;`
@@explanation
`andThen` builds a new function that runs one step after another, so folding the list gives the whole pipeline. The counter keeps its state in an object created per call to `counter`, which is why two counters never interfere.
