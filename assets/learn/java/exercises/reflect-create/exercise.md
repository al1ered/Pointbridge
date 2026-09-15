---
title: Create instances reflectively
lesson: reflect-obfuscation
minutes: 12
needs: class-tokens, generic-methods, if-else, instanceof-pattern, new-objects, program-structure, reflection, static-methods, string-concat, throw-illegal-argument, try-catch-basics
---
@@prompt
Module systems often create modules from a list of classes. Write `static <T> T create(Class<T> type)` in `Main.java`:

- Calls the class's **no-argument constructor**, even if it's private, and returns the new object.
- If there's no no-argument constructor, throw `IllegalArgumentException` whose message contains the class's simple name.
- If the constructor itself throws a `RuntimeException`, rethrow that exception unchanged.

You'll need `getDeclaredConstructor` and `newInstance` (see *Creating instances*).
@@checks
public constructors: a class with a public no-arg constructor is created
private constructors: a private no-arg constructor is used too
no such constructor: classes without a no-arg constructor are rejected with their name
constructor failures pass through: exceptions from the constructor are rethrown unchanged
@@hint
`Constructor<T> c = type.getDeclaredConstructor();` then `c.setAccessible(true); return c.newInstance();`.
@@hint
`NoSuchMethodException` means no matching constructor; `InvocationTargetException.getCause()` is what the constructor threw.
@@explanation
`getDeclaredConstructor()` with no arguments looks up exactly the no-arg constructor regardless of visibility. Translating reflection's checked exceptions into the errors a direct `new` would produce keeps the method pleasant to use.
