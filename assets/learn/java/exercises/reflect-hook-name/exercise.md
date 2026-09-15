---
title: Find a method by its hook
lesson: reflect-obfuscation
minutes: 5
needs: annotations, boolean-logic, class-tokens, for-each, if-else, interfaces, program-structure, reflection, static-methods, string-equals, unknown-wildcard
---
@@prompt
`Main.java` declares `@Retention(RetentionPolicy.RUNTIME) @interface Hook { String value(); }`. Finish `static String hookedMethod(Class<?> type, String hook)`: look through the class's declared methods and return the **name** of the one whose `@Hook` value equals `hook`, or `null` when none matches — the loop from the first example in this lesson.
You'll need `equals` and `getDeclaredMethods` (see *Loops* in *Conditions, switch and loops* and *The key classes* in *Reflection: looking at classes at runtime*).
@@checks
finds the hooked method: returns the method's name whatever it is called
unknown hook: returns null
@@hint
The method name may be obfuscated; the annotation value isn't.
@@hint
Loop over `type.getDeclaredMethods()` and read `m.getAnnotation(Hook.class)`.
@@hint
`for (Method m : type.getDeclaredMethods()) { Hook h = m.getAnnotation(Hook.class); if (h != null && h.value().equals(hook)) return m.getName(); } return null;`
@@explanation
Annotation values survive renaming, so finding methods by `@Hook("onAttack")` keeps working after ProGuard turns `onAttack` into `a`.
