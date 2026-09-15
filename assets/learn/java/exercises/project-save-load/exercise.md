---
title: Save and load module state
lesson: project-persistence
minutes: 20
needs: access-modifiers, arrays, boolean-logic, break-continue, chars, classes-objects, collections-basics, compound-assignment, for-each, if-else, lambda-basics, new-objects, parse-numbers, primitive-types, static-methods, string-concat, string-equals, string-methods, try-catch-basics
---
@@prompt
`SavedModule.java` (given) has `name()`, `isEnabled()`/`setEnabled`, `key()`/`setKey`, and `settings()` — a mutable `Map<String, String>` in insertion order. Setting names and values never contain `|`, `;`, `=` or newlines.

Write `ModuleState` in `ModuleState.java`:

- `static String save(List<SavedModule> modules)` — one line per module in the given order: `name|enabled|key|k=v;k=v` (settings in map order, empty after the last `|` when there are none), lines joined with `\n`.
- `static int load(String text, List<SavedModule> modules)` — for each line whose module name matches a module (exact name), apply `enabled`, `key` and every setting **the module already has**. Skip lines with an unknown module, the wrong number of `|` parts, or an unparsable enabled/key (apply nothing from such a line). Ignore unknown settings and pairs without `=`. Return how many modules were updated.

You'll need `String.join` (see *Everyday methods* in *Strings and StringBuilder*).
@@checks
save format: modules are written one per line in the documented format
round trip: loading saved text restores enabled, keys and settings
unknown modules and settings: unknown modules and unknown settings are ignored
malformed lines: broken lines are skipped without affecting others
@@hint
`String.join("\n", lines)` builds the text; `line.split("\\|", -1)` keeps empty trailing parts.
@@hint
Parse `enabled` with `equals("true")`/`equals("false")` and the key with `Integer.parseInt` inside a try; only apply the line when both parse.
@@explanation
A strict writer and a forgiving reader is the right pair for config files: the output is always well-formed, while loading applies whatever still makes sense and skips the rest. Parsing a whole line before applying any of it keeps a broken line from half-applying.
