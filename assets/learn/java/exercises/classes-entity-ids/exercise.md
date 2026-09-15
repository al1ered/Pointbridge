---
title: Ids from a shared counter
lesson: classes-static
minutes: 5
needs: access-modifiers, classes-objects, compound-assignment, final-fields, primitive-types, static-fields
---
@@prompt
Every `Entity` should get its own id: `1` for the first one made, `2` for the next, and so on. `Entity.java` has a `static int nextId` shared by all entities. Finish the constructor so it gives the new entity the current `nextId` and then moves the counter on.

You'll need the *static* idea from the top of this lesson: one copy of the field, shared by every object.
@@checks
ids count up: each new entity gets the next number
@@hint
Where does the next id live, and is it one per object or one for the class?
@@hint
Read `nextId` into the `id` field, then add one to `nextId`.
@@hint
`id = nextId; nextId++;` — or in one step, `id = nextId++;`
@@explanation
`nextId` is `static`, so there's a single counter for the whole class. Each constructor call copies its current value and increments it, so ids never repeat.
