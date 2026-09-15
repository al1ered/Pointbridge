---
title: A bow is a weapon
lesson: oop-interfaces
minutes: 5
needs: access-modifiers, classes-objects, final-fields, interfaces, new-objects, override, primitive-types, println, program-structure, this-keyword
---
@@prompt
`Main.java` declares `interface Weapon { int damage(); }` and a class `Bow implements Weapon`. Finish `Bow` so that `damage()` returns **twice** its `power`. Code that only knows about `Weapon` should then work with a bow.
You'll need interfaces and implements (see *Program to the interface*).
@@checks
bow damage: a Bow with power 3 does 6 damage
used through the interface: a Weapon variable holding a Bow calls Bow's damage
@@hint
`damage` is the method the interface promises; the class decides what it does.
@@hint
Read the `power` field inside `damage`.
@@hint
`return power * 2;`
@@explanation
`Bow` implements `Weapon`, so a `Weapon w = new Bow(3)` can call `w.damage()`, and Java runs `Bow`'s version. That's polymorphism: the caller depends on the interface, not the class.
