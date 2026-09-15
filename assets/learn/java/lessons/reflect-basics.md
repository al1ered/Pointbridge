---
title: Reflection: looking at classes at runtime
minutes: 14
exercises: reflect-simple-name, reflect-call, reflect-fields
teaches: reflection
---
**Reflection** lets code inspect and use classes it didn't know about at compile time: list their fields and methods, read private state, call methods by name.

```java
Class<?> type = target.getClass();
Method method = type.getDeclaredMethod("onEnable");   // declared in this class, any visibility
method.setAccessible(true);                            // allow calling a private method
Object result = method.invoke(target);                 // call it
```

### The key classes
- `Class<?>`: `getDeclaredFields()`, `getDeclaredMethods()`, `getDeclaredConstructor(...)`, `getSuperclass()`.
- `Field`: `get(obj)`, `set(obj, value)`, `getType()`, `getModifiers()` (check `Modifier.isStatic(...)`).
- `Method`: `invoke(obj, args...)`, `getParameterCount()`, `getReturnType()`.
- `getDeclared…` sees private members of *that* class only; `get…` (without "Declared") sees public members including inherited ones. To find a private member declared in a superclass, walk `getSuperclass()` yourself.

### Exceptions
`invoke` wraps anything the called method throws in `InvocationTargetException`; the real exception is `getCause()`. Lookups throw `NoSuchMethodException`/`NoSuchFieldException`, and access problems `IllegalAccessException`.

### The costs
Reflection is slow compared with direct calls (look things up once and cache the `Method`), bypasses compile-time checking (a typo is a runtime error), and on newer Java versions deep reflection into JDK internals is blocked by the module system.

### Names and flags
`c.getName()` is the full name (`java.lang.String`), `c.getSimpleName()` the short one (`String`). Every `Field` and `Method` has `getName()`, and `isSynthetic()` is true for members the compiler generated (skip those when listing a class's own fields).

:::modding
Mods reach into Minecraft's private fields with reflection or, better, with Fabric's access wideners and mixin `@Accessor`s — which generate direct access at load time and don't pay reflection's cost every call.
:::

:::quiz reflect-ite
You `invoke` a method that throws `IllegalStateException`. What does `invoke` throw?
- [ ] The `IllegalStateException` itself
- [x] An `InvocationTargetException` whose cause is the `IllegalStateException`
- [ ] Nothing, it returns null
> Reflection wraps the target's exception so you can tell it apart from lookup or access failures. Unwrap it with `getCause()`.
:::
