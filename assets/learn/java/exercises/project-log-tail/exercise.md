---
title: Read the end of a log
lesson: project-files
minutes: 12
needs: boolean-logic, collections-basics, exceptions, if-else, immutability, lambda-basics, math-helpers, nio-files, primitive-types, program-structure, static-methods, streams, string-case, string-methods, try-with-resources
---
@@prompt
In `Main.java` write:

- `static List<String> tail(Path file, int n) throws IOException` — the last `n` lines of the file, in order. Fewer lines than `n` gives all of them; `n <= 0` or a missing file gives an empty list. A trailing newline at the end of the file doesn't count as an extra empty line.
- `static long countMatching(Path file, String word) throws IOException` — how many lines contain `word`, ignoring case. Read the file with `Files.lines` and close it properly. A missing file gives `0`.

You'll need `subList` and `Files.lines` (see *Helpers for the exercises* and *Streams of lines*).
@@checks
last lines: the last n lines come back in order
short files and edge cases: fewer lines, n of 0 and missing files are handled
counts matching lines: lines containing the word are counted ignoring case
@@hint
`Files.readAllLines(file)` already ignores a final trailing newline. `lines.subList(Math.max(0, size - n), size)` gives the tail.
@@hint
`try (Stream<String> lines = Files.lines(file)) { return lines.filter(...).count(); }`
@@explanation
`readAllLines` plus `subList` is simple and fine for normal logs; a huge log would call for reading backwards, but that's rarely needed. `Files.lines` in try-with-resources counts without loading the whole file and always releases the handle.
