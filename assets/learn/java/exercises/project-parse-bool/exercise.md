---
title: Read a boolean from text
lesson: project-settings
minutes: 5
needs: boolean-logic, if-else, new-objects, primitive-types, program-structure, static-methods, string-case, string-concat, string-equals, string-methods, throw-illegal-argument
---
@@prompt
Finish `static boolean parseBool(String text)` in `Main.java`: `"true"` or `"on"` give `true`, `"false"` or `"off"` give `false`, ignoring case and surrounding spaces. Anything else throws `IllegalArgumentException`.
@@checks
true and on: true and on in any case are true
false and off: false and off in any case are false
rejects other text: anything else throws
@@hint
Strip first, then compare without caring about case.
@@hint
`equalsIgnoreCase` handles `TRUE`, `True` and `true` at once.
@@hint
`String t = text.strip(); if (t.equalsIgnoreCase("true") || t.equalsIgnoreCase("on")) return true; if (t.equalsIgnoreCase("false") || t.equalsIgnoreCase("off")) return false; throw new IllegalArgumentException("not a boolean: " + text);`
@@explanation
Settings files are written by people, so accepting `on`/`off` and any case is friendlier, while rejecting everything else catches typos instead of silently turning them into `false`.
