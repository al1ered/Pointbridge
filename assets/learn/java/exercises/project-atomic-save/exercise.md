---
title: Save a config atomically
lesson: project-files
minutes: 15
needs: exceptions, lambda-capture, nio-files, program-structure, static-methods, ternary, try-catch-basics
---
@@prompt
In `Main.java` write:

- `static void saveAtomically(Path file, String text) throws IOException` — creates missing parent folders, writes `text` to a temporary file **in the same folder**, then moves it over `file` (atomically when supported, otherwise a normal replacing move). No temporary file may be left behind.
- `static String readOrDefault(Path file, String fallback) throws IOException` — the file's text, or `fallback` if it doesn't exist.

You'll need `getParent`, `toAbsolutePath`, `Files.createDirectories` and `Files.createTempFile` (see *Helpers for the exercises* and *Save atomically*).
@@checks
writes the text: the file contains the text afterwards
replaces existing files: saving again replaces the old content
creates folders: missing parent folders are created
no leftovers: only the target file remains in the folder
read or default: existing files are read and missing ones give the fallback
@@hint
`Files.createDirectories(file.toAbsolutePath().getParent())` makes the folders.
@@hint
`Path temp = Files.createTempFile(file.toAbsolutePath().getParent(), "save-", ".tmp");` then `Files.move(temp, file, REPLACE_EXISTING, ATOMIC_MOVE)` inside a try, catching `AtomicMoveNotSupportedException` for the fallback.
@@explanation
Writing beside the target and moving over it means the real file is never half-written, and creating the temp file in the same folder keeps the move a cheap rename on the same file system. The fallback keeps it working where atomic moves aren't available.
