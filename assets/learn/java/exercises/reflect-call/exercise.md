---
title: Call a method by name
lesson: reflect-basics
minutes: 15
needs: boolean-logic, break-continue, class-tokens, if-else, instanceof-pattern, new-objects, program-structure, reflection, static-methods, string-concat, throw-illegal-argument, try-catch-basics, unknown-wildcard
---
@@prompt
Write `static Object callNoArgs(Object target, String methodName)` in `Main.java`:

- Finds a method with that name and **no parameters** declared on the target's class **or any superclass**, whatever its visibility, and calls it on `target`, returning the result (`null` for `void`).
- No such method: throw `IllegalArgumentException` with the method name in the message.
- If the called method throws a `RuntimeException`, rethrow **that exception** (not the reflection wrapper). Wrap other exceptions in a `RuntimeException`.

You'll need Reflection: Class, Method and Field, `getDeclaredMethod`, `getSuperclass` and `invoke` (see *The key classes*).
@@checks
public methods: a public method is called and its result returned
private methods: private methods are called too
inherited methods: methods declared in a superclass are found
missing methods: a missing method throws IllegalArgumentException
exceptions pass through: the method's own RuntimeException is rethrown unchanged
@@hint
Loop `for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass())` and try `c.getDeclaredMethod(methodName)`; catch `NoSuchMethodException` and keep looking.
@@hint
Call `setAccessible(true)` before `invoke`. Catch `InvocationTargetException e` and inspect `e.getCause()`.
@@explanation
`getDeclaredMethod` only searches one class, so walking the superclass chain finds inherited private methods. Unwrapping `InvocationTargetException` makes reflective calls fail the same way direct calls would.
