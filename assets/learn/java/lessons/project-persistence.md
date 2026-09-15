---
title: Capstone 4: saving and loading module state
minutes: 13
exercises: project-save-line, project-save-load
---
Players expect their modules, keybinds and settings to survive a restart. The last piece is a **save format** and a **tolerant loader**.

A simple line-based format keeps it readable and diff-friendly:

```text
KillAura|true|82|range=4.0;mode=Single
Velocity|false|-1|horizontal=0.5;vertical=1.0
```

Each line: name, enabled, key, then `setting=value` pairs separated by `;`.

### Tolerant loading
Configs outlive code. Between versions, modules get renamed or removed and settings change. A good loader:
- **ignores unknown modules** (maybe from an older version),
- **ignores unknown settings** instead of adding them,
- **skips malformed lines** instead of throwing away the whole file,
- applies everything it *can*, and reports how much it applied.

```java
for (String line : text.split("\n")) {
    String[] parts = line.split("\\|", -1);
    if (parts.length != 4) continue;                   // malformed: skip it
    Module module = byName.get(parts[0]);
    if (module == null) continue;                      // unknown module: skip it
    // parse enabled and key; skip the line if they don't parse
}
```

### Round trips are the test
The strongest check for a save format is: save, load into fresh objects, save again, and compare. If the two texts match, nothing was lost.

:::modding
With the settings, module manager, event bus and persistence from this unit, you've built the skeleton of a client mod's core. The Minecraft-specific parts — mixins and rendering — plug into exactly these pieces.
:::

:::quiz persist-tolerant
A saved config mentions `FlyHack`, which no longer exists. What should loading do?
- [ ] Throw, so the user notices
- [x] Skip that line and apply the rest
- [ ] Create a placeholder module named FlyHack
> Throwing would reset every other setting the user had. Skipping unknown entries keeps configs working across versions.
:::
