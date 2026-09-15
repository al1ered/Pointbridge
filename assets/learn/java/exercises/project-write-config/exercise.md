---
title: Write the config back
lesson: project-config
minutes: 15
needs: access-modifiers, boolean-logic, chars, classes-objects, collections-basics, if-else, lambda-basics, maps, new-objects, primitive-types, static-methods, string-methods, stringbuilder
---
@@prompt
`ConfigParser.java` (given) contains a working `parse` for the format. Write `static String write(Map<String, String> values)` in `ConfigWriter.java` so that `ConfigParser.parse(write(values))` gives back **the same map**, with this layout:

1. Keys without a dot first, sorted, as `key = value`.
2. Then each section (the part before the **first** dot), sorted by name: a blank line, `[section]`, then its keys (the part after the first dot) sorted, as `key = value`.

No blank line before the first line. Lines end with `\n`.
@@checks
round trip: parsing the written text gives the same map
empty map: an empty map writes text that parses to an empty map
exact layout [format]: top-level keys, then sorted sections with sorted keys and blank lines between
@@hint
Split keys with `indexOf('.')`: `-1` means top level. A `TreeMap<String, TreeMap<String, String>>` groups and sorts sections and keys in one go.
@@hint
Use a `StringBuilder`; before each `[section]`, append `"\n"` only if the builder isn't empty.
@@hint
Collect plain keys in one `TreeMap` and `section.key` entries in a `TreeMap<String, TreeMap<String, String>>`, write `key = value` lines, and for each section `if (!out.isEmpty()) out.append('\n'); out.append('[').append(section).append("]\n");` before its keys.
@@explanation
Grouping into sorted maps makes the output stable, so saving an unchanged config produces an identical file. The round-trip check guards the important property; the layout check makes the file pleasant to edit by hand.
