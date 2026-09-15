---
title: Read an annotation
lesson: reflect-annotations
minutes: 5
needs: annotations, boolean-logic, class-tokens, interfaces, program-structure, static-methods, ternary, unknown-wildcard
---
@@prompt
`Main.java` declares `@Retention(RetentionPolicy.RUNTIME) @interface Beta { String reason(); }`. Finish `static String betaReason(Class<?> type)`: when the class carries `@Beta`, return its `reason()`; otherwise return `null`. You'll need `getAnnotation` (see *Reading annotations*).
@@checks
annotated class: returns the reason
plain class: returns null
@@hint
`getAnnotation` returns `null` when the annotation isn't there.
@@hint
`Beta beta = type.getAnnotation(Beta.class);`
@@hint
`Beta beta = type.getAnnotation(Beta.class); return beta == null ? null : beta.reason();`
@@explanation
With `RUNTIME` retention the annotation is kept in the class file and visible to reflection. `getAnnotation` gives you an object whose methods return the values written in the annotation.
