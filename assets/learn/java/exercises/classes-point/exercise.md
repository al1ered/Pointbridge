---
title: A point that knows its distance
lesson: classes-basics
minutes: 5
needs: access-modifiers, classes-objects, math-helpers, primitive-types, this-keyword
---
@@prompt
Finish `Point.java`, a tiny class like `Vec3` in this lesson:

- The constructor `Point(int x, int z)` stores both values in the fields `x` and `z`.
- `int manhattan()` returns how many blocks you walk from `0, 0` along the grid: `Math.abs(x) + Math.abs(z)`.

You'll need `this.x = x` (see *Instance methods use `this`*).
@@checks
constructor stores the values: new Point(3, -4) has x 3 and z -4
manhattan distance: walking distance ignores direction
@@hint
The parameters have the same names as the fields. How do you tell them apart?
@@hint
`this.x` is the field, plain `x` is the parameter.
@@hint
In the constructor: `this.x = x; this.z = z;` and in `manhattan`: `return Math.abs(x) + Math.abs(z);`
@@explanation
Inside the constructor the parameter `x` hides the field `x`, so `this.x = x` copies the parameter into the field. Once the fields are set, instance methods like `manhattan` read them directly.
