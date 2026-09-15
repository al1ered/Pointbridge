---
title: Areas with record patterns
lesson: modern-patterns
minutes: 12
needs: collections-basics, compound-assignment, for-each, math-helpers, primitive-types, program-structure, record-patterns, static-methods, switch-expression, switch-patterns
---
@@prompt
`Shape.java` (given) defines the sealed interface `Shape` with the nested records `Shape.Circle(double radius)`, `Shape.Rect(double width, double height)` and `Shape.Triangle(double base, double height)`.

Write `static double area(Shape shape)` in `Main.java` with a `switch` that uses **record patterns**, and `static double totalArea(java.util.List<Shape> shapes)`.

You'll need record patterns (see *Record patterns*).
@@checks
circle: a circle's area uses its radius
rect: a rectangle's area is width times height
triangle: a triangle's area is half base times height
total: totalArea adds up a mixed list
@@hint
`case Shape.Circle(double r) -> Math.PI * r * r;` deconstructs the record in the case label.
@@hint
A triangle's area is `base * height / 2`.
@@explanation
Record patterns pull the components out right where they're used, and the sealed interface makes the switch exhaustive without `default`.
