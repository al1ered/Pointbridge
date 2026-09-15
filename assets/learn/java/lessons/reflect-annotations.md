---
title: Annotations: declaring and reading them
minutes: 14
exercises: reflect-beta-reason, reflect-settings
teaches: annotations
---
An **annotation** is metadata attached to code: `@Override`, `@Deprecated`, `@Inject`. You can declare your own and read them with reflection.

```java
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)     // keep it in the class file AND visible at runtime
@Target(ElementType.FIELD)              // only allowed on fields
public @interface Setting {
    String name();
    double min() default 0;
    double max() default 1;
}
```

Annotation members look like methods and can have defaults. Use it:

```java
public class KillAura {
    @Setting(name = "Range", min = 1, max = 6)
    private double range = 4.0;
}
```

### Reading annotations

```java
for (Field field : module.getClass().getDeclaredFields()) {
    Setting setting = field.getAnnotation(Setting.class);
    if (setting == null) continue;
    field.setAccessible(true);
    double value = ((Number) field.get(module)).doubleValue();
    System.out.println(setting.name() + " = " + value + " (" + setting.min() + ".." + setting.max() + ")");
}
```

### Retention matters
- `SOURCE`: gone after compiling (`@Override`, Lombok).
- `CLASS` (the default): in the class file but invisible to reflection — tools like bytecode processors can read it.
- `RUNTIME`: readable with `getAnnotation`. Forget this and `getAnnotation` returns `null` for no obvious reason.

:::modding
Mixin annotations (`@Mixin`, `@Inject`, `@At`) are read by the Mixin framework while classes load; a settings system that builds the ClickGui from `@Setting` fields is the same idea applied to your own code.
:::

:::quiz retention
Your annotation has no `@Retention`, and `field.getAnnotation(Setting.class)` always returns `null`. Why?
- [ ] Fields can't be annotated
- [x] The default retention is `CLASS`, which isn't visible to reflection at runtime
- [ ] `getAnnotation` only works on methods
> Add `@Retention(RetentionPolicy.RUNTIME)` to make the annotation readable while the program runs.
:::
