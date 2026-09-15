---
title: A predicate from a number
lesson: fp-lambdas
minutes: 5
needs: boolean-logic, functional-interfaces, lambda-basics, primitive-types, program-structure, static-methods
---
@@prompt
Finish `static Predicate<Integer> atLeast(int min)` in `Main.java`: return a `Predicate` whose `test` says whether a number is at least `min`. `atLeast(10).test(12)` is `true`, `atLeast(10).test(9)` is `false`.
You'll need predicate, Function, Supplier and friends.
@@checks
tests against the minimum: numbers at or above min pass, below fail
@@hint
Return a lambda: a parameter, an arrow and a boolean.
@@hint
The lambda can use `min`, because `min` never changes.
@@hint
`return n -> n >= min;`
@@explanation
The lambda captures `min` from the method call, so each call to `atLeast` builds a different predicate. That works because `min` is effectively final.
