---
title: Split a key = value line
lesson: project-config
minutes: 5
needs: arrays, chars, if-else, primitive-types, program-structure, static-methods, string-methods
---
@@prompt
Finish `static String[] keyValue(String line)` in `Main.java`: split the line at the **first** `=` and return `{key, value}`, both with spaces stripped. Return `null` when there's no `=` or the key is empty.
@@checks
splits at the first =: key and value are stripped, later = stay in the value
bad lines: no = or no key gives null
@@hint
`indexOf('=')` finds the first equals sign, or `-1`.
@@hint
`substring(0, eq)` is the key and `substring(eq + 1)` the value; strip both.
@@hint
`int eq = line.indexOf('='); if (eq <= 0) return null; String key = line.substring(0, eq).strip(); if (key.isEmpty()) return null; return new String[]{key, line.substring(eq + 1).strip()};`
@@explanation
Splitting at the first `=` (not every `=`) keeps values like `a=b` intact, and stripping lets people write `range = 4` or `range=4`.
