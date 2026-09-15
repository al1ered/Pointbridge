---
title: Files with java.nio.file
minutes: 14
exercises: project-count-lines, project-atomic-save, project-log-tail
teaches: nio-files
---
`java.nio.file` is the modern file API: `Path` names a location, `Files` does the work.

```java
Path dir = Path.of(System.getProperty("user.home"), ".minecraft", "config");
Path file = dir.resolve("nil.json");

Files.createDirectories(dir);                    // no error if it exists
Files.writeString(file, json);                   // UTF-8 by default
String text = Files.readString(file);
List<String> lines = Files.readAllLines(file);
boolean there = Files.exists(file);
```

### Streams of lines
`Files.lines(path)` reads lazily — good for big logs — but it holds the file open, so always use try-with-resources:

```java
try (Stream<String> lines = Files.lines(logFile)) {
    return lines.filter(l -> l.contains("ERROR")).count();
}
```

### Save atomically
If the game crashes halfway through `writeString`, the config is left **half written** and fails to load next time. The fix is to write a temporary file in the same folder and **move** it over the real one in one atomic step:

```java
Path temp = file.resolveSibling(file.getFileName() + ".tmp");
Files.writeString(temp, text);
Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
```

Readers then always see either the old file or the new one. Some file systems don't support atomic moves (`AtomicMoveNotSupportedException`); fall back to a normal replacing move there.

### Helpers for the exercises
- `path.toAbsolutePath().getParent()` is the folder a file lives in.
- `Files.createTempFile(folder, "save-", ".tmp")` makes a new empty file with a unique name in that folder.
- `Files.deleteIfExists(path)` removes a file and doesn't complain when it's already gone.
- `list.subList(from, to)` is a view of part of a list: `lines.subList(lines.size() - 10, lines.size())` is the last ten lines.

:::modding
Config corruption after a crash is one of the most common "all my settings reset" bug reports. Atomic saves fix it for the price of three lines.
:::

:::quiz files-lines
Why wrap `Files.lines(path)` in try-with-resources?
- [ ] It returns a list that must be cleared
- [x] The stream keeps the file open until it's closed
- [ ] It's required for UTF-8
> `Files.lines` reads lazily from an open file handle. Without closing, handles leak — and on Windows the file can't be deleted or replaced.
:::
