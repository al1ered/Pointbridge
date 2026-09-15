---
title: Bool, number and mode settings
lesson: project-settings
minutes: 20
needs: access-modifiers, arithmetic, boolean-logic, classes-objects, collections-basics, compound-assignment, final-fields, for-loop, hex-and-bits, if-else, immutability, inheritance, math-helpers, math-round, new-objects, number-to-text, override, parse-numbers, primitive-types, string-case, string-concat, string-equals, string-methods, ternary, this-keyword, throw-illegal-argument, try-catch-basics
---
@@prompt
`Setting.java` (given) is the abstract base from the lesson. Write three subclasses:

- `BoolSetting(String name, boolean value)` in `BoolSetting.java`: `boolean get()`, `void set(boolean)`, `void toggle()`; serializes as `true`/`false`; `deserialize` accepts `true`/`false` in any case, anything else returns `false` and changes nothing.
- `NumberSetting(String name, double value, double min, double max, double step)` in `NumberSetting.java`: `double get()`, `void set(double)` clamps to `min..max` and snaps to the nearest multiple of `step` above `min` (the constructor's value goes through `set` too); `deserialize` parses a number (then `set`s it) or returns `false` for bad text.
- `ModeSetting(String name, List<String> modes, String value)` in `ModeSetting.java`: `String get()`, `void set(String)` matches a mode **ignoring case** (storing the mode's own spelling) and throws `IllegalArgumentException` for unknown names, `void cycle()` moves to the next mode and wraps; `deserialize` returns `false` for unknown names.

You'll need turning values into text, `Boolean.toString`, `Double.isNaN` and `Double.parseDouble` (see *Converting between numbers* in *Types, numbers and conversions* and *Values to and from text*).
@@checks
bool setting: set, toggle and text conversion work
number clamps and snaps: numbers are clamped to the range and snapped to the step
number text: numbers survive serialize and deserialize, bad text is rejected
mode setting: modes match ignoring case, cycle wraps and unknown modes are rejected
deserialize uses the rules: deserialized values are validated like set
@@hint
`serialize` for numbers can be `Double.toString(value)`; `Double.parseDouble` throws `NumberFormatException` for bad text.
@@hint
Snap first, then clamp: `double snapped = min + Math.round((v - min) / step) * step; value = Math.max(min, Math.min(max, snapped));`
@@hint
For modes, store the list and the current index; `cycle()` is `index = (index + 1) % modes.size()`.
@@explanation
Each setting type enforces its own invariant in `set`, and `deserialize` reuses `set`, so values from the GUI and from config files obey the same rules. The base class lets the config system treat all settings uniformly.
