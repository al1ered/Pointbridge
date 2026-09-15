---
title: Mana you can't overspend
lesson: classes-encapsulation
minutes: 5
needs: access-modifiers, classes-objects, compound-assignment, if-else, primitive-types
---
@@prompt
`Mana.java` keeps its `current` field `private`. Finish `boolean spend(int amount)`:

- If there's enough mana, take `amount` away and return `true`.
- If there isn't, change nothing and return `false`.

The rule to protect: mana never goes below zero.
@@checks
spending with enough mana: spend takes the amount and returns true
not enough mana: spend refuses, returns false and leaves mana unchanged
@@hint
Check before you change anything.
@@hint
Compare `amount` with `current` first; only subtract when it fits.
@@hint
`if (amount > current) return false; current -= amount; return true;`
@@explanation
Because `current` is private, `spend` is the only way to lower it, so checking there keeps the invariant true for every caller.
