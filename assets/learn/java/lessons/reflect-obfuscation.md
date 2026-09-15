---
title: Obfuscation, ProGuard and fragile names
minutes: 13
exercises: reflect-hook-name, reflect-hooks, reflect-create
teaches: obfuscation
---
**Obfuscators** like ProGuard shrink and rename classes, methods and fields in the final jar: `KillAura.findTarget()` becomes `a.b()`. The code still works, because every direct call was renamed consistently.

What breaks is anything that finds code **by name at runtime**:
- reflection with string names (`getDeclaredMethod("findTarget")`)
- `Class.forName("nilware.nil.module.impl.combat.KillAura")`
- serialization formats that store field names
- event systems that look up handler methods by naming convention

### Fixes
1. **Keep rules**: tell ProGuard not to rename certain members (`-keep class ... { @nilware.nil.Hook *; }`). Keep rules are why annotated members survive.
2. **Find by annotation, not by name**: annotations survive renaming (if kept), so `method.getAnnotation(Hook.class)` still finds the method after `findTarget` became `b`.
3. **Avoid reflection**: direct references (method references, interfaces, registries built in code) are renamed together with their targets.

```java
for (Method m : type.getDeclaredMethods()) {
    Hook hook = m.getAnnotation(Hook.class);
    if (hook != null && hook.value().equals("onAttack")) return m;   // works whatever m is called
}
```

### Minecraft's own names
Minecraft itself is obfuscated; Yarn (or Mojang) mappings map names like `method_5773` back to `tick`. Loom remaps your mod against the mappings when you build, which is also why a string passed to reflection or to a mixin target must use the right namespace.

### Creating instances
`type.getDeclaredConstructor().newInstance()` calls the no-argument constructor; pass parameter types to `getDeclaredConstructor(String.class)` for others, and call `setAccessible(true)` first when it's private. Failures inside the constructor arrive wrapped in `InvocationTargetException`.

:::modding
If a feature works in `runClient` but not in the obfuscated release jar, look for string-based reflection first. A test that runs the obfuscated jar (the `obfuscate` task) catches this before users do.
:::

:::quiz obf-annotation
After obfuscation, which lookup still finds the right method (with annotations kept)?
- [ ] `getDeclaredMethod("onAttack")`
- [x] The method whose `@Hook("onAttack")` annotation matches
- [ ] `Class.forName` with the original class name
> The obfuscator renames the method, but a kept annotation's value is data, not a name, so it survives unchanged.
:::
