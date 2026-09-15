---
title: A hook every second
lesson: oop-abstract
minutes: 5
needs: access-modifiers, arithmetic, boolean-logic, classes-objects, compound-assignment, if-else, inheritance, override, primitive-types
---
@@prompt
`Timer.java` is an abstract class: its `final` method `tick()` counts ticks and calls the abstract hook `onTick(int ticks)`. Finish `SecondCounter.java`, a subclass whose `onTick` adds one to `seconds` every time `ticks` is a multiple of 20.
You'll need extends, abstract classes and super (see *Interface or abstract class?*).
@@checks
counts whole seconds: 40 ticks make 2 seconds, 39 make 1
@@hint
The base class already counts; your subclass only reacts in the hook.
@@hint
`ticks % 20 == 0` is true on ticks 20, 40, 60…
@@hint
`if (ticks % 20 == 0) seconds++;`
@@explanation
The abstract base class owns the sequence (count, then call the hook) and marks `tick` `final` so subclasses can't break it. A subclass only fills in `onTick` — the template method pattern.
