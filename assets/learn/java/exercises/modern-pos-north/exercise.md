---
title: One step north
lesson: modern-records
minutes: 5
needs: access-modifiers, new-objects, primitive-types, records
---
@@prompt
`Pos.java` is `record Pos(int x, int z)`. Add behaviour to it: finish `Pos north()`, which returns a **new** position one block north, meaning `z` is one smaller. Records can't change their fields, so you return a new record.
You'll need records (see *Compact constructors validate*).
@@checks
one block north: north() lowers z by one and keeps x
the original doesn't change: calling north() leaves the original position as it was
@@hint
A record's fields are final: you can't assign to `z`.
@@hint
Build a new `Pos` from the current `x` and `z`.
@@hint
`return new Pos(x, z - 1);`
@@explanation
Records are immutable, so "changing" one means returning a new record. Inside the record, the components `x` and `z` are available as fields.
