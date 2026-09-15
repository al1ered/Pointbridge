---
title: A typed setting
lesson: generics-classes
minutes: 12
needs: access-modifiers, classes-objects, final-fields, generic-classes, objects-helpers, primitive-types, string-equals, this-keyword
---
@@prompt
Write the generic class `Setting<T>` in `Setting.java`:

- `Setting(String name, T defaultValue)` — the value starts at the default.
- `String name()`, `T get()`, `void set(T value)`.
- `void reset()` — back to the default.
- `boolean isDefault()` — whether the current value **equals** the default (use `equals`, not `==`; values may be `null`).
@@checks
starts at the default: get returns the default and isDefault is true
set and reset: set changes the value and reset restores it
equality not identity: isDefault compares with equals
works with any type: the same class holds booleans, numbers and strings
@@hint
Declare the class as `public class Setting<T>` and use `T` for the fields and method types.
@@hint
`java.util.Objects.equals(value, defaultValue)` handles `null` on either side.
@@explanation
One generic class covers every setting type with full type safety. `Objects.equals` compares by value and tolerates `null`, which `==` wouldn't: `new String("x")` isn't `==` to `"x"`.
