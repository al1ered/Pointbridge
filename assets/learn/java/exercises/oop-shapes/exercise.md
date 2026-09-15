---
title: Shapes behind one interface
lesson: oop-interfaces
minutes: 12
needs: access-modifiers, classes-objects, collections-basics, compound-assignment, final-fields, for-each, interfaces, math-helpers, override, primitive-types, program-structure, static-methods, this-keyword
---
@@prompt
`Shape.java` (given) declares `double area()`. Write:

- `Circle` in `Circle.java` — `Circle(double radius)`, implements `Shape`.
- `Rect` in `Rect.java` — `Rect(double width, double height)`, implements `Shape`.
- `static double totalArea(List<Shape> shapes)` in `Main.java` — the sum of all areas (`0` for an empty list).

You'll need `Math.PI` (see *The Math class* in *Types, numbers and conversions*).
@@checks
circle area: a circle's area is pi times radius squared
rect area: a rectangle's area is width times height
total area: the areas of mixed shapes add up
@@hint
Each class needs `implements Shape` and a `public double area()` method.
@@hint
`Math.PI * radius * radius` for the circle. `totalArea` just loops and calls `area()` — it never needs to know which shape it has.
@@explanation
`totalArea` only uses the `Shape` contract, so it works for circles, rectangles and any shape added later. Each class keeps its own formula next to its own data.
