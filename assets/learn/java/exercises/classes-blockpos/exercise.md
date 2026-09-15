---
title: Positions that work in a HashSet
lesson: classes-equality
minutes: 12
needs: access-modifiers, boolean-logic, classes-objects, equals-hashcode, final-fields, if-else, instanceof-pattern, objects-helpers, override, primitive-types, string-concat, this-keyword
---
@@prompt
`BlockPos.java` has three `final int` fields `x`, `y`, `z` and a constructor. Override:

- `equals(Object o)` — two positions are equal when all three coordinates are equal.
- `hashCode()` — consistent with `equals`.
- `toString()` — returns `BlockPos(x, y, z)`, for example `BlockPos(1, 64, -3)`.
@@checks
equal positions: same coordinates are equal, both ways
different positions: any differing coordinate makes them unequal
null and other types: equals returns false for null and non-positions
works in a HashSet: equal positions are found and deduplicated
toString [format]: prints BlockPos(x, y, z)
@@hint
Start `equals` with `if (!(o instanceof BlockPos other)) return false;` — that also handles `null`.
@@hint
`Objects.hash(x, y, z)` gives a hash code built from the same fields `equals` compares.
@@explanation
`equals` compares the three coordinates after a pattern-matching `instanceof`, which rejects `null` and other types. `hashCode` combines the same fields, so equal positions share a bucket and hash-based collections find them.
