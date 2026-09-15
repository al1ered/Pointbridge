---
title: Health into hearts
lesson: basics-types
minutes: 5
needs: double-division, integer-division, primitive-types, println, program-structure, static-methods
---
@@prompt
Minecraft shows health as hearts: every **2** health points is one heart, so 20 health is 10 hearts and 7 health is 3.5 hearts. Finish the two methods in `Main.java`:

- `static double hearts(int health)` — the exact number of hearts, halves included: `7` gives `3.5`.
- `static int fullHearts(int health)` — only the full hearts: `7` gives `3`.

You'll need the difference between `7 / 2` and `7 / 2.0` (see *Integer division and overflow* and *Converting between numbers*).
@@checks
exact hearts keep the half: 7 health is 3.5 hearts
full hearts drop the half: 7 health is 3 full hearts
@@hint
One method needs whole numbers only and the other needs the fraction. Which kind of division gives which?
@@hint
Dividing two `int`s drops the fraction; dividing by `2.0` keeps it.
@@hint
`return health / 2.0;` for `hearts`, and `return health / 2;` for `fullHearts`.
@@explanation
`health / 2` divides two `int`s, so Java drops the fraction: exactly the full hearts. Writing `2.0` makes the division happen in `double`, so the half heart survives.
