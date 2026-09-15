---
title: Damage by difficulty
lesson: basics-flow
minutes: 12
needs: primitive-types, println, program-structure, static-methods, string-case, switch-expression
---
@@prompt
Write `static double damageMultiplier(String difficulty)` in `Main.java` using a `switch`:

- `"peaceful"` → `0.0`
- `"easy"` → `0.5`
- `"normal"` → `1.0`
- `"hard"` → `1.5`
- anything else → `1.0`

Letter case must not matter: `"HARD"` and `"Hard"` count as `"hard"`.

You'll need toLowerCase and equalsIgnoreCase and switch expressions with arrows (see *Comparing text* and *Switch expressions*).
@@checks
known difficulties: each of the four names gives its multiplier
any letter case: upper and mixed case work too
unknown names: anything else gives 1.0
@@hint
A switch expression with `->` arms and a `default` arm fits this well.
@@hint
Normalise the text before switching: `difficulty.toLowerCase()`.
@@explanation
Lower-casing once before the `switch` handles every spelling of the same name. The arrow form of `switch` can't fall through, and `default` covers unknown names, so the method always returns something sensible.
