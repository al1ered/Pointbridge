---
title: Find hooks by annotation
lesson: reflect-obfuscation
minutes: 15
needs: annotations, boolean-logic, class-tokens, collections-basics, comparators, for-each, if-else, instanceof-pattern, new-objects, program-structure, reflection, static-methods, string-concat, string-equals, throw-illegal-argument, try-catch-basics, unknown-wildcard
---
@@prompt
`Hook.java` (given) is a runtime method annotation `@Hook("name")`. Obfuscated classes have meaningless method names, so hooks must be found by their annotation value.

In `Main.java` write:

- `static Method findHook(Class<?> type, String hookName)` — the method **declared in `type`** (any visibility) annotated with `@Hook(hookName)`, or `null`.
- `static List<String> hookNames(Class<?> type)` — every hook name declared in `type`, sorted.
- `static Object callHook(Object target, String hookName)` — finds the hook on the target's class and calls it with **no arguments** (making it accessible first); throws `IllegalArgumentException` when there's no such hook.
@@checks
finds by annotation: hooks are found whatever the method is called
missing hook: an unknown hook gives null
hook names: hook names are listed sorted
calls hooks: callHook invokes private hooks and rejects unknown ones
@@hint
Loop over `type.getDeclaredMethods()` and read `m.getAnnotation(Hook.class)`.
@@hint
In `callHook`, `setAccessible(true)` then `invoke(target)`; unwrap `InvocationTargetException` if you want nicer errors.
@@explanation
Searching by annotation value decouples lookups from method names, so renaming (by an obfuscator or a refactor) doesn't break them — as long as the annotation is kept at runtime.
