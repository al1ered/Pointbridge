---
title: A default toggle
lesson: oop-defaults
minutes: 12
needs: access-modifiers, boolean-logic, classes-objects, compound-assignment, default-methods, interfaces, new-objects, override, primitive-types, static-methods, this-keyword
---
@@prompt
`Toggleable.java` declares `boolean isOn()` and `void setOn(boolean on)`.

1. Add a **default** method `void toggle()` to `Toggleable` that flips the state using the two abstract methods.
2. Add a **static** method `static Toggleable of(boolean on)` to `Toggleable` that returns a new `Switch` in that state.
3. Write `Switch` in `Switch.java`: a class implementing `Toggleable` that stores the state and counts how many times `setOn` was called (`int changes()`).
@@checks
switch stores state: setOn and isOn work
default toggle: toggle flips any Toggleable, even one written elsewhere
static factory: Toggleable.of creates a switch in the given state
@@hint
The default is one line: `setOn(!isOn());`.
@@hint
`of` can create a `Switch`, call `setOn(on)` and return it.
@@hint
`default void toggle() { setOn(!isOn()); }` and `static Toggleable of(boolean on) { Switch s = new Switch(); s.setOn(on); return s; }`
@@explanation
The default method works for every implementation because it only uses the interface's own abstract methods; the check even toggles a class you never saw. The static factory keeps construction next to the interface without exposing the implementation type.
