---
title: One module per line
lesson: project-persistence
minutes: 5
needs: arrays, boolean-logic, parse-numbers, primitive-types, program-structure, static-methods, string-concat, string-methods
---
@@prompt
Module state is saved one line per module, as `name|enabled|key`. Finish two methods in `Main.java`:

- `static String saveLine(String name, boolean enabled, int key)` — for example `KillAura|true|82`.
- `static boolean enabledFrom(String line)` — reads the middle part back; malformed lines (not exactly three parts) count as `false`.
You'll need `Boolean.parseBoolean` (see *Converting between numbers* in *Types, numbers and conversions*).
@@checks
writes a line: the three parts joined with |
reads enabled back: the middle part is parsed, bad lines give false
@@hint
Joining is string concatenation; reading is `split`.
@@hint
`|` means "or" in a split pattern, so split on `"\\|"`.
@@hint
`String[] parts = line.split("\\|", -1); return parts.length == 3 && Boolean.parseBoolean(parts[1]);`
@@explanation
`split` takes a regular expression, where `|` is special, so it has to be escaped as `\\|`. Checking the part count first means a damaged line is skipped instead of crashing the load.
