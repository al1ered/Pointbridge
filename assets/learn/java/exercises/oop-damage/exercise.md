---
title: Kinds of damage
lesson: oop-interfaces
minutes: 12
needs: access-modifiers, classes-objects, collections-basics, compound-assignment, final-fields, for-each, interfaces, math-helpers, override, primitive-types, program-structure, static-methods, this-keyword
---
@@prompt
`DamageSource.java` (given) declares `double damageAgainst(double armor)`. Write two implementations:

- `Melee` in `Melee.java` — `Melee(double base)`. Armor absorbs half its value: `base - armor * 0.5`, but never below `0`.
- `Magic` in `Magic.java` — `Magic(double base)`. Ignores armor completely.

Then write `static double total(List<DamageSource> hits, double armor)` in `Main.java`.
@@checks
melee uses armor: armor reduces melee damage by half its value
melee never negative: heavy armor stops melee damage at 0
magic ignores armor: magic always deals its base damage
total mixes kinds: total adds up every hit against the same armor
@@hint
Both classes store `base` in a private final field and implement `damageAgainst`.
@@hint
`Math.max(0, base - armor * 0.5)` keeps melee damage from going negative.
@@explanation
Each damage type owns its rule. `total` asks every hit the same question through the interface, so a third kind of damage never needs a change to `total`.
