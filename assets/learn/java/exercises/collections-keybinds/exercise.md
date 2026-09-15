---
title: Keybinds in an EnumMap
lesson: collections-special
minutes: 12
needs: access-modifiers, boolean-logic, class-tokens, classes-objects, collections-basics, enums, final-fields, for-each, if-else, lambda-basics, list-api, maps, new-objects, primitive-types, special-collections
---
@@prompt
`Action.java` (given) is an enum of actions (`TOGGLE_GUI`, `ZOOM`, `FREECAM`, `PANIC`). Write `Keybinds` in `Keybinds.java`:

- `void bind(Action action, int key)` — binds the key. A key can belong to **only one action**: binding a key that's in use moves it from the old action.
- `int keyFor(Action action)` — the bound key, or `-1`.
- `Action actionFor(int key)` — the action on that key, or `null`.
- `void unbind(Action action)`.
- `java.util.Map<Action, Integer> all()` — every binding, in the enum's declaration order.

You'll need `entrySet`, `getKey`, `getOrDefault` and `getValue` (see *Iterating* in *Maps: counting, grouping and defaults*, *The methods that save you code* in *Maps: counting, grouping and defaults* and *Read-only views*).
@@checks
bind and look up: keys and actions find each other
one action per key: rebinding a used key removes it from the old action
unbind: unbinding removes the key
declaration order: all lists bindings in enum order
@@hint
Store bindings in an `EnumMap<Action, Integer>` — it iterates in declaration order automatically.
@@hint
In `bind`, first remove any other action holding the same key (`map.values().remove(key)` or a loop), then put.
@@explanation
`EnumMap` gives fast lookups by action and a stable order for free. Enforcing one action per key in `bind` keeps the reverse lookup unambiguous.
