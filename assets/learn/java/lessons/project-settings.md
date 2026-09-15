---
title: Capstone 1: typed settings
minutes: 14
exercises: project-parse-bool, project-settings
---
The rest of this unit builds a small module system like the one in a client mod, in plain Java. First: **settings** — the values a module exposes to the ClickGui and saves to disk.

A shared base class holds the name and defines the two operations every setting needs for persistence:

```java
public abstract class Setting {
    private final String name;
    protected Setting(String name) { this.name = name; }
    public String name() { return name; }

    public abstract String serialize();                // to text for the config file
    public abstract boolean deserialize(String text);  // from text; false if the text was unusable
}
```

Each kind of setting owns its own rules:

- **BoolSetting**: `true`/`false`, with `toggle()`.
- **NumberSetting**: a `double` with `min`, `max` and a `step`. Every value is **clamped** to the range and **snapped** to the step from `min` — a slider can never produce `4.37` when the step is `0.5`.
- **ModeSetting**: one of a fixed list of names, with `cycle()` for clicking through modes.

### Rules belong in the setter
Validation happens in `set`, and `deserialize` goes through `set`. Then a hand-edited config file with `range = 999` can't sneak past the rules — it's clamped exactly like a slider drag would be.

### Snapping floating point
`min + Math.round((value - min) / step) * step` snaps, but floating point can give `2.5000000000000004`. That's fine for storage; compare with a tolerance and format for display.

### Values to and from text
`Boolean.toString(true)` and `Double.toString(0.5)` turn values into text (like `String.valueOf`), and `Double.parseDouble` reads them back. `Double.isNaN(x)` checks for "not a number", the value you get from `0.0 / 0.0`, which compares unequal even to itself.

:::modding
This is the shape of nilmod's settings: the ClickGui draws a toggle, a slider or a mode button per setting type, and the config system only ever calls `serialize` and `deserialize`.
:::

:::quiz settings-deserialize
Why should `deserialize` call `set` instead of assigning the field directly?
- [ ] It's faster
- [x] Config files then go through the same clamping and validation as the GUI
- [ ] `set` is the only way to parse text
> One code path for every change means a broken or hand-edited config can never produce a value the GUI couldn't.
:::
