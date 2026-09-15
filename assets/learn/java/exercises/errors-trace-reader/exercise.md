---
title: A stack trace reader
lesson: errors-stack-traces
minutes: 10
---
@@prompt
Write two methods in `Main.java` that read stack-trace **text**:

- `static String rootCause(String trace)` — the exception line of the **last** `Caused by: ` section, without the `Caused by: ` prefix. With no "Caused by", the first line of the trace. Both trimmed.
- `static String firstFrame(String trace, String packagePrefix)` — the first `at ` frame (anywhere in the trace, top to bottom) whose class name starts with `packagePrefix`, returned as the text after `at ` (for example `nilware.nil.Foo.bar(Foo.java:12)`), or `null` if there is none. Frames may start with tabs or spaces, and some carry a module prefix like `java.base/` which isn't part of the class name.
@@checks
root cause of a chain: the last Caused by line is returned
no cause: without Caused by the first line is returned
first project frame: the first frame from the package is found
module prefixes and none: module prefixes are ignored and a missing frame gives null
@@hint
Split with `trace.split("\n")` (or `trace.lines()`) and `strip()` each line.
@@hint
For frames: a stripped line starting with `at ` is a frame; the rest after `at ` may begin with `something/` — remove everything up to the first `/` before checking the prefix, but return the original text after `at `.
@@explanation
Stack traces are line-oriented, so simple string handling reads them reliably: the last "Caused by" wins for the root cause, and frames are matched by class-name prefix after dropping the optional module part.
