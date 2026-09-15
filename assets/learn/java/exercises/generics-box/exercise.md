---
title: A box for anything
lesson: generics-classes
minutes: 5
needs: access-modifiers, classes-objects, generic-classes, this-keyword
---
@@prompt
Finish the generic class `Box<T>` in `Box.java`, like `Setting<T>` in this lesson:

- `void set(T value)` stores a value.
- `T get()` returns the stored value (`null` before anything was set).
You'll need writing generic classes (see *A generic class*).
@@checks
stores and returns a value: get returns what set stored, for any type
@@hint
`T` stands for whatever type the box was created with.
@@hint
Keep the value in the `value` field.
@@hint
`this.value = value;` in `set` and `return value;` in `get`.
@@explanation
`T` is a type parameter: `Box<String>` stores strings and `Box<Integer>` stores integers, with the compiler checking both, all from one class.
