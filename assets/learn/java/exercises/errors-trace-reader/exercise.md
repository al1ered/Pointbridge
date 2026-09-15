---
title: A stack trace reader
lesson: errors-stack-traces
minutes: 15
needs: arrays, boolean-logic, break-continue, chars, for-each, if-else, primitive-types, program-structure, stack-traces, static-methods, string-methods, ternary
---
@@prompt
Write two methods in `Main.java` that read stack-trace **text**:

- `static String rootCause(String trace)` — the exception line of the **last** `Caused by: ` section, without the `Caused by: ` prefix. With no "Caused by", the first line of the trace. Both trimmed.
- `static String firstFrame(String trace, String packagePrefix)` — the first `at ` frame (anywhere in the trace, top to bottom) whose class name starts with `packagePrefix`, returned as the text after `at ` (for example `nilware.nil.Foo.bar(Foo.java:12)`), or `null` if there is none. Frames may start with tabs or spaces, and some carry a module prefix like `java.base/` which isn't part of the class name.

You'll need break and continue and `indexOf` (see *Loops* in *Conditions, switch and loops* and *Everyday methods* in *Strings and StringBuilder*).
@@checks
root cause of a chain: the last Caused by line is returned
no cause: without Caused by the first line is returned
first project frame: the first frame from the package is found
module prefixes and none: module prefixes are ignored and a missing frame gives null
@@hint
Split with `trace.split("\n")` (or `trace.lines()`) and `strip()` each line.
@@hint
For frames: a stripped line starting with `at ` is a frame; the rest after `at ` may begin with `something/` — remove everything up to the first `/` before checking the prefix, but return the original text after `at `.
@@hint
For `rootCause`, keep the first line and replace it with `t.substring("Caused by: ".length()).strip()` for every `Caused by: ` line. For `firstFrame`, take `t.substring(3).strip()`, cut off anything before a `/` that comes before the `(`, and return the frame when that class name `startsWith(packagePrefix)`.
@@explanation
Stack traces are line-oriented, so simple string handling reads them reliably: the last "Caused by" wins for the root cause, and frames are matched by class-name prefix after dropping the optional module part.
