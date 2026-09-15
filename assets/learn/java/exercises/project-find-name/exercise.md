---
title: Find a module ignoring case
lesson: project-modules
minutes: 5
needs: collections-basics, for-each, if-else, program-structure, static-methods, string-case, string-equals
---
@@prompt
Finish `static String findIgnoringCase(List<String> names, String wanted)` in `Main.java`: return the name from the list that matches `wanted` ignoring case (so `.toggle killaura` finds `KillAura`), or `null` when there isn't one.
@@checks
finds regardless of case: returns the name as written in the list
unknown names: returns null
@@hint
Loop over the names and compare each one with `wanted`.
@@hint
`equalsIgnoreCase` compares without caring about case.
@@hint
`for (String name : names) if (name.equalsIgnoreCase(wanted)) return name; return null;`
@@explanation
Returning the list's spelling (not the typed one) keeps output consistent, and ignoring case makes chat commands forgiving.
