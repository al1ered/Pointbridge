---
title: Parse the config format
lesson: project-config
minutes: 15
needs: arrays, boolean-logic, break-continue, chars, collections-basics, compound-assignment, for-loop, if-else, maps, new-objects, primitive-types, program-structure, static-methods, string-concat, string-methods, ternary, throw-illegal-argument
---
@@prompt
Write `static Map<String, String> parse(String text)` in `Main.java` for the format in the lesson:

- lines are trimmed; blank lines and lines starting with `#` are skipped;
- `[section]` makes later keys `section.key` (the name is trimmed);
- `key = value` splits at the first `=`, key and value trimmed; a later duplicate key replaces the earlier value;
- a line that is none of these, or has an empty key, throws `IllegalArgumentException` whose message contains `line N` (1-based).

You'll need `endsWith`.
@@checks
keys and values: plain keys are parsed and trimmed
comments and blanks: comments and blank lines are ignored
sections: section names prefix their keys
values with equals: values keep their own = characters
errors name the line: bad lines throw with their line number
@@hint
Loop over `text.split("\n", -1)` with an index so you know the line number.
@@hint
`int eq = line.indexOf('=');` — `eq <= 0` means there's no key. The key is `line.substring(0, eq).strip()`, the value `line.substring(eq + 1).strip()`.
@@explanation
A line-by-line loop with a current section keeps the parser small. Splitting at the first `=` protects values, and throwing with the line number turns a broken config into a one-line fix for the user.
