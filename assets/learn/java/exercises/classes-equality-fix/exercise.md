---
title: Fix a broken equals
lesson: classes-equality
minutes: 7
---
@@prompt
`Enchantment.java` compares enchantments wrongly: its `equals` uses `==` on the `name` string and it never overrides `hashCode`, so enchantments read from a config file don't match and duplicates pile up in sets.

Fix the class so two enchantments are equal when their `name` text and `level` are equal, and equal enchantments have equal hash codes. Keep the constructor and fields as they are.
@@checks
equal by value: enchantments with the same name text and level are equal
different values: a different name or level is not equal
hash codes agree: equal enchantments have equal hash codes and deduplicate in a set
@@hint
`==` on two `String`s checks whether they're the same object. Text built at runtime is a different object even when the characters match.
@@hint
Use `name.equals(other.name)` (or `Objects.equals`) and add `hashCode` with `Objects.hash(name, level)`.
@@explanation
String contents need `equals`, and `hashCode` must be overridden whenever `equals` is. The test builds names at runtime, which is exactly how config-file values arrive, so `==` fails there even though it often looks fine with literals.
