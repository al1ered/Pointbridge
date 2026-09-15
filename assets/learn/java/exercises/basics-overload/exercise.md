---
title: Two ways to call damage
lesson: basics-methods
minutes: 5
needs: primitive-types, println, program-structure, static-methods, string-concat
---
@@prompt
Write two **overloads** of `damage` in `Main.java`:

- `static int damage(int base)` — just the base damage.
- `static int damage(int base, int bonus)` — base plus bonus.

Both are already declared; fill in their bodies. You'll need the *Overloading* section.
@@checks
one argument: damage(base) returns the base
two arguments: damage(base, bonus) adds the bonus
@@hint
The compiler picks the overload from how many arguments you pass.
@@hint
Each method just returns a value made from its own parameters.
@@hint
`return base;` and `return base + bonus;`
@@explanation
Both methods share the name `damage` but have different parameter lists, so they're overloads. `damage(5)` calls the first and `damage(5, 2)` the second — the compiler decides at compile time.
