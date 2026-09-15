---
title: Capstone 2: modules and a module manager
minutes: 14
exercises: project-find-name, project-module-manager
---
A **module** is a feature that can be switched on and off: KillAura, Zoom, FreeCam. The **module manager** owns all of them: it registers modules at startup, finds them by name for commands, handles keybinds, and lists what's enabled for the HUD.

```java
public class ModuleManager {
    private final Map<String, Module> byName = new LinkedHashMap<>();

    public void register(Module module) {
        String key = module.name().toLowerCase(Locale.ROOT);
        if (byName.containsKey(key)) throw new IllegalArgumentException("Duplicate module " + module.name());
        byName.put(key, module);
    }

    public Optional<Module> find(String name) {
        return Optional.ofNullable(byName.get(name.strip().toLowerCase(Locale.ROOT)));
    }
}
```

### Design choices worth copying
- **Case-insensitive names**: players type `.toggle killaura`; store names lower-cased as map keys and keep the original for display.
- **Fail fast on duplicates**: two modules with the same name is a bug; catch it at startup, not when a command silently toggles the wrong one.
- **Return `Optional` from lookups** so commands handle "no such module" explicitly.
- **Derived views** (`enabled()`, `byCategory()`) are computed from the registry and sorted, so the HUD and the ClickGui never disagree about order.

### Keybinds
A key can be bound to several modules; pressing it toggles all of them. `-1` means unbound, so it must never match a real key press.

### Case-insensitive order
`String.CASE_INSENSITIVE_ORDER` is a ready-made `Comparator<String>` that ignores case, so `sort(String.CASE_INSENSITIVE_ORDER)` puts "aura" before "Blink". It also works as the second step of a chain: `Comparator.comparing(Module::category).thenComparing(Module::name, String.CASE_INSENSITIVE_ORDER)`.

:::modding
nilmod's `ModuleManager` does exactly this job. Keeping it free of rendering code — just a registry plus lookups — makes it easy to test and to reuse from commands, keybinds and the GUI.
:::

:::quiz modules-optional
A chat command does `.toggle zoomm` (a typo). What's the best behaviour for `find`?
- [ ] Throw `NullPointerException`
- [x] Return an empty `Optional` so the command can say "No module named zoomm"
- [ ] Toggle the closest match without telling the user
> An explicit "not found" lets the caller give clear feedback instead of crashing or guessing.
:::
