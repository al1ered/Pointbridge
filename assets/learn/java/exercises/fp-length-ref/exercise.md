---
title: A method reference as a value
lesson: fp-method-refs
minutes: 5
needs: functional-interfaces, lambda-basics, program-structure, static-methods
---
@@prompt
Finish `static Function<String, Integer> lengthOf()` in `Main.java`: return a function that gives a string's length, written as a **method reference** instead of a lambda.
@@checks
measures strings: the function returns each string's length
@@hint
`s -> s.length()` works, but the lesson shows a shorter form.
@@hint
An instance method of an arbitrary object: `Type::method`.
@@hint
`return String::length;`
@@explanation
`String::length` is an "instance method of an arbitrary object" reference: the function's argument becomes the string whose `length` is called.
