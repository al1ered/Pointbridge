---
title: The first frame of a trace
lesson: errors-stack-traces
minutes: 5
needs: for-each, if-else, program-structure, static-methods, string-methods
---
@@prompt
Finish `static String firstFrame(String trace)` in `Main.java`: return the first line that starts with `at ` once its leading spaces are removed, without those spaces — that's where the exception was thrown. Return `null` when there is no such line.
You'll need `split` (see *Everyday methods* in *Strings and StringBuilder*).
@@checks
finds the first frame: returns the first at line, stripped
no frames: text without frames gives null
@@hint
Look at the trace line by line.
@@hint
`trace.split("\n")` gives the lines; `line.strip().startsWith("at ")` finds frames.
@@hint
`for (String line : trace.split("\n")) { String t = line.strip(); if (t.startsWith("at ")) return t; } return null;`
@@explanation
The first `at` line under the exception message is the innermost frame: the method that threw. Reading from the top is how you find where a crash started.
