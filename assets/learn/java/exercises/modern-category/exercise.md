---
title: Look up categories by name
lesson: modern-enums
minutes: 12
needs: access-modifiers, boolean-logic, enums, final-fields, for-each, if-else, new-objects, static-methods, string-case, string-concat, string-equals, string-methods, this-keyword, throw-illegal-argument
---
@@prompt
Finish the enum `Category` in `Category.java`. It has the constants `COMBAT`, `MOVEMENT`, `RENDER`, `PLAYER` and `MISC`, each with a display name (`"Combat"`, `"Movement"` and so on). Add:

- `String displayName()`.
- `static Category byName(String name)` — finds a category by its constant name **or** display name, ignoring case and surrounding spaces. Unknown names throw `IllegalArgumentException` with the name in the message.

You'll need `equalsIgnoreCase`, `name` and `strip` (see *Behaviour per constant*, *What every enum gets* and *Everyday methods* in *Strings and StringBuilder*).
@@checks
display names: each constant has its display name
lookup ignores case: names match regardless of case and spaces
unknown names throw: an unknown name throws IllegalArgumentException
message names the input [format]: the exception message mentions the unknown name
@@hint
Store the display name in a field set by the enum's constructor.
@@hint
In `byName`, `strip()` the input and loop over `values()`, comparing with `equalsIgnoreCase` against both `name()` and `displayName()`.
@@explanation
Looping over `values()` gives a case-insensitive lookup that `valueOf` can't do. Throwing with the bad name in the message makes config mistakes easy to spot.
