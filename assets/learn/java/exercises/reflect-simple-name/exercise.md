---
title: What type is this?
lesson: reflect-basics
minutes: 5
needs: program-structure, static-methods
---
@@prompt
Finish `static String typeName(Object value)` in `Main.java`: the short class name of the object, like `String` or `ArrayList`. You'll need `getClass()` and `getSimpleName()` (see *The key classes* and *Names and flags*).
@@checks
short class names: returns the simple name of the runtime class
@@hint
Every object can tell you its runtime class.
@@hint
`value.getClass()` gives a `Class<?>`; ask it for its short name.
@@hint
`return value.getClass().getSimpleName();`
@@explanation
`getClass()` returns the object's actual runtime class, even when the variable's type is `Object`, and `getSimpleName()` drops the package.
