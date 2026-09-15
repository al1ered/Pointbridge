---
title: A module base class
lesson: oop-abstract
minutes: 9
---
@@prompt
Write the abstract class `Module` in `Module.java`:

- `Module(String name)` and `String name()`.
- `boolean isEnabled()` — `false` at first.
- `final void toggle()` — flips the state, then calls `onEnable()` when it became enabled or `onDisable()` when it became disabled.
- `protected abstract void onEnable()` and `protected void onDisable()` (empty by default).

Then write `Sprint` in `Sprint.java`, extending `Module` with the name `"Sprint"`, that counts how many times it was enabled: `int enables()`.
@@checks
starts disabled: a new module is disabled and has its name
toggle flips the state: toggling twice returns to disabled
hooks run in order: onEnable runs when enabled and onDisable when disabled
sprint counts enables: Sprint counts only enables, not disables
@@hint
`toggle()` changes the field first, then checks the new value to decide which hook to call.
@@hint
`Sprint` needs a constructor that calls `super("Sprint")` and an `onEnable()` override that increments a counter.
@@explanation
The base class owns the enabled flag and the order of operations, so every module behaves the same. `Sprint` only adds its own counter in the hook — it can't forget to update the flag because it never touches it.
