---
title: Dump an object's fields
lesson: reflect-basics
minutes: 9
---
@@prompt
Write `static Map<String, Object> fieldValues(Object object)` in `Main.java`. It returns every **non-static** field of the object — private ones included, and fields declared in superclasses too — as name → value, **sorted by name**. If a subclass and a superclass both declare a field with the same name, keep the subclass's.
@@checks
private fields: private field values are read
static fields skipped: static fields are left out
superclass fields: fields declared in superclasses are included and shadowed names keep the subclass value
sorted by name: the map iterates in name order
@@hint
Walk the class chain with `getSuperclass()` and use `getDeclaredFields()` on each class.
@@hint
Skip `Modifier.isStatic(field.getModifiers())`, call `setAccessible(true)`, and use a `TreeMap` with `putIfAbsent` (the subclass is visited first).
@@explanation
Declared fields are per class, so walking from the object's class upward sees everything, and `putIfAbsent` keeps the nearest declaration for shadowed names. A `TreeMap` gives name order for free.
