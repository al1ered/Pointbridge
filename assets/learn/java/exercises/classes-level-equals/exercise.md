---
title: Levels that compare by value
lesson: classes-equality
minutes: 5
needs: access-modifiers, boolean-logic, classes-objects, equals-hashcode, final-fields, instanceof-pattern, objects-helpers, override, primitive-types, this-keyword
---
@@prompt
`Level.java` wraps one `int`. Two `Level`s with the same value should count as equal, also inside a `HashSet`. Override `equals` and `hashCode`, following the `BlockPos` example in *The contract*.
You'll need @Override, overriding equals, hashCode and toString, instanceof with a binding variable and objects.equals and Objects.hash (see *The contract*).
@@checks
equal values are equal: new Level(3) equals another new Level(3)
works in a HashSet: a set finds a level with the same value
different values differ: Level 3 is not Level 4, and not null
@@hint
The default `equals` only says yes for the very same object.
@@hint
In `equals`, check `o instanceof Level other` and compare `value`; `hashCode` must agree for equal levels.
@@hint
`return o instanceof Level other && value == other.value;` and `return Integer.hashCode(value);` (or `Objects.hash(value)`).
@@explanation
`HashSet` finds the bucket with `hashCode` and then confirms with `equals`, so both have to be based on the same field. `instanceof` with a binding also handles `null`, since `null instanceof Level` is false.
