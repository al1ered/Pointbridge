---
title: Rebuild HUD text only when it changes
lesson: perf-allocation
minutes: 12
needs: access-modifiers, boolean-logic, classes-objects, if-else, overflow, primitive-types, string-concat
---
@@prompt
Write `HudText` in `HudText.java` with `String fpsText(int fps)` returning `FPS: 144`.

It's called every frame, and the FPS value usually doesn't change between frames. Return the **same `String` object** as last time when `fps` is unchanged, and build a new string only when it changes — so repeated calls allocate nothing.
@@checks
text: the text shows the value
reuses the string [structure]: an unchanged value returns the identical String object
rebuilds on change: a new value gives new text
no allocation when unchanged [structure]: repeated calls with the same value allocate nothing
@@hint
Keep the last `fps` and the last `String` in fields.
@@hint
Start the cached value at something impossible (like `Integer.MIN_VALUE`) so the first call always builds the text.
@@explanation
Caching the last input and output turns a per-frame allocation into one allocation per change. It's the simplest and most effective optimisation for any text a HUD redraws every frame.
