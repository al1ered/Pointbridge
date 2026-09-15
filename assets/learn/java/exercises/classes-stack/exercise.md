---
title: An item stack that respects its limit
lesson: classes-encapsulation
minutes: 15
needs: access-modifiers, boolean-logic, classes-objects, compound-assignment, constants, final-fields, if-else, math-helpers, new-objects, primitive-types, string-concat, this-keyword, throw-illegal-argument
---
@@prompt
Write `ItemStack` in `ItemStack.java`. A stack holds up to **64** of one item.

- `ItemStack(String item, int count)` — `count` must be `1..64`, otherwise throw `IllegalArgumentException`.
- `String item()` and `int count()`.
- `int add(int amount)` — adds as many as fit (up to 64) and **returns how many didn't fit**. `amount` below `0` throws `IllegalArgumentException`.
- `boolean take(int amount)` — removes `amount` if the stack has at least that many and returns `true`; otherwise changes nothing and returns `false`.

You'll need constants with static final (see *Fail fast on bad input*).
@@checks
valid stacks: item and count are stored
rejects bad counts: counts outside 1..64 throw
add returns the overflow: it fills up to 64 and reports the rest
take is all or nothing: taking too many changes nothing
@@hint
`int space = 64 - count;` is how many still fit.
@@hint
`add` adds `Math.min(space, amount)` and returns `amount` minus what it added.
@@explanation
Returning the leftover from `add` lets the caller move it to the next slot, and the stack never exceeds its limit. `take` checks first and only then changes the count, so a failed call leaves no half-done change.
