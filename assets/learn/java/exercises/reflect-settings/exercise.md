---
title: Settings from annotations
lesson: reflect-annotations
minutes: 15
needs: access-modifiers, annotations, arrays, boolean-logic, break-continue, class-tokens, collections-basics, for-each, if-else, lambda-basics, maps, new-objects, primitive-types, program-structure, reflection, static-methods, string-concat, throw-illegal-argument, try-catch-basics
---
@@prompt
`Setting.java` (given) declares a runtime annotation for fields: `@Setting(name, min, max)`.

In `Main.java` write:

- `static List<String> describe(Object module)` — for every field of the module's class annotated with `@Setting` (numeric fields: `int`, `long`, `float`, `double`), a line `Range: 4.0 (1.0..6.0)`: the setting's name, the value and the range as `double`s. Sorted by setting name.
- `static List<String> invalid(Object module)` — the names of settings whose value is below `min` or above `max`, sorted.

Fields without `@Setting` are ignored, private ones included.

You'll need `forEach` and `max`.
@@checks
describes settings: every annotated field gets a line with value and range
sorted by name: lines are sorted by setting name
ignores other fields: fields without the annotation are skipped
invalid values: settings outside their range are reported
@@hint
`field.getAnnotation(Setting.class)` is `null` for unannotated fields. Call `setAccessible(true)` before `field.get(module)`.
@@hint
The value comes back boxed: `((Number) field.get(module)).doubleValue()`. Build lines with `name + ": " + value + " (" + min + ".." + max + ")"`.
@@explanation
Annotations turn plain fields into self-describing settings: one reflective loop can build a GUI, validate config, or save values, without a registry that has to be kept in sync by hand.
