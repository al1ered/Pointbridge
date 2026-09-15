---
title: A small vector class
lesson: classes-basics
minutes: 12
needs: access-modifiers, classes-objects, final-fields, math-helpers, new-objects, primitive-types, this-keyword
---
@@prompt
Finish `Vec3.java`. A `Vec3` has three `final double` fields `x`, `y` and `z`, set by the constructor `Vec3(double x, double y, double z)`. Add:

- `double length()` — the vector's length.
- `Vec3 add(Vec3 other)` — a **new** vector that is the sum; neither vector changes.
- `Vec3 scale(double factor)` — a **new** vector with every component multiplied by `factor`.
@@checks
constructor stores values: x, y and z hold what was passed in
length: the length of (2, 3, 6) is 7
add returns a new vector: the sum is right and the originals are unchanged
scale returns a new vector: every component is multiplied and the original is unchanged
@@hint
The constructor needs `this.x = x;` and the same for `y` and `z`.
@@hint
`add` and `scale` should end with `return new Vec3(...);` — don't assign to the fields (they're `final` anyway).
@@explanation
Final fields assigned once in the constructor make `Vec3` a small value object. Operations that return new instances can be chained (`a.add(b).scale(2)`) and never change a vector someone else is holding.
