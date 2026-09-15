---
title: Throw your own exception
lesson: errors-resources
minutes: 5
needs: boolean-logic, classes-objects, if-else, inheritance, new-objects, program-structure, static-methods, string-methods, throw-illegal-argument, try-with-resources
---
@@prompt
`Main.java` declares `class ModuleException extends RuntimeException`. Finish `static void requireName(String name)`: when the name is `null` or blank, throw a `ModuleException` whose message says the name is missing; otherwise do nothing.
You'll need try-with-resources and custom exceptions (see *Custom exceptions*).
@@checks
valid names pass: a real name throws nothing
missing names throw: null and blank names throw ModuleException
@@hint
Check for `null` before calling methods on the name.
@@hint
`name == null || name.isBlank()` covers both cases.
@@hint
`if (name == null || name.isBlank()) throw new ModuleException("module name is missing");`
@@explanation
A custom unchecked exception names the problem precisely, so callers can catch `ModuleException` specifically, and the message says what was wrong.
