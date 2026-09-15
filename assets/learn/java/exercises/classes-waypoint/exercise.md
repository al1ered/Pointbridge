---
title: An immutable waypoint
lesson: classes-immutable
minutes: 12
needs: access-modifiers, classes-objects, collections-basics, final-fields, immutability, new-objects, this-keyword
---
@@prompt
Write `Waypoint` in `Waypoint.java` as an **immutable** class:

- `Waypoint(String name, List<String> tags)`.
- `String name()` and `List<String> tags()`.
- `Waypoint withName(String name)` — a new waypoint with the other name and the same tags.

Changing the list you passed in afterwards must not change the waypoint, and callers must not be able to change the waypoint through `tags()`.
@@checks
stores values: name and tags come back
copies the input list: changing the original list afterwards has no effect
tags can't be changed through the getter: adding to tags() fails or doesn't affect the waypoint
withName: returns a new waypoint and leaves the original alone
@@hint
`List.copyOf(tags)` makes an unmodifiable copy in one call.
@@hint
`withName` should be `return new Waypoint(name, tags);` — the original's fields never change.
@@explanation
Copying on the way in protects against the caller's list changing later, and an unmodifiable copy protects against changes through the getter. "Changing" the name builds a new object, so every existing reference keeps seeing the same waypoint.
