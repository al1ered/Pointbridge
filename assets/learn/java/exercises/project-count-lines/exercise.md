---
title: Count the real lines
lesson: project-files
minutes: 5
needs: boolean-logic, compound-assignment, exceptions, for-each, if-else, nio-files, primitive-types, program-structure, static-methods, string-methods
---
@@prompt
Finish `static int countNonBlank(Path file)` in `Main.java`: read the file with `Files.readAllLines` and count the lines that aren't blank.
You'll need reading and writing files with java.nio.file and `Files.readAllLines` (see *Save atomically*).
@@checks
counts non-blank lines: blank and whitespace-only lines don't count
@@hint
`Files.readAllLines(file)` gives a `List<String>`.
@@hint
Count the lines where `line.isBlank()` is false.
@@hint
`int count = 0; for (String line : Files.readAllLines(file)) if (!line.isBlank()) count++; return count;`
@@explanation
`readAllLines` reads the whole file as UTF-8 lines. `isBlank` treats lines of only spaces or tabs as empty too.
