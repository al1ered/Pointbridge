---
title: Tool tiers with damage
lesson: modern-enums
minutes: 5
needs: access-modifiers, enums, final-fields, primitive-types, this-keyword
---
@@prompt
`Tier.java` is an enum whose constants carry a damage value: `WOOD(2)`, `STONE(4)`, `IRON(6)`. Finish the constructor so it stores the value, and `damage()` so it returns it — like `displayName` in *What every enum gets*.
You'll need enums, values() and valueOf (see *What every enum gets*).
@@checks
each tier's damage: WOOD 2, STONE 4, IRON 6
@@hint
The number in brackets after each constant is passed to the constructor.
@@hint
Store the parameter in the `damage` field; the accessor returns the field.
@@hint
`this.damage = damage;` and `return damage;`
@@explanation
Enum constants are objects created once, with the arguments you list after each name. Fields and methods on the enum give each constant its own data.
