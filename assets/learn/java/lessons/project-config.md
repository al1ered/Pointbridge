---
title: A tiny config format and its parser
minutes: 14
exercises: project-key-value, project-parse-config, project-write-config
teaches: config-parsing
---
JSON is great for machines, but a small `key = value` format is easy for players to edit by hand. Writing its parser is a good exercise in careful string handling and **good error messages**.

```text
# nil config
theme = lain

[killaura]
range = 4.0
mode = Single

[velocity]
horizontal = 0.5
```

The rules:
- Lines are trimmed. Blank lines and lines starting with `#` are ignored.
- `[name]` starts a section; following keys are stored as `name.key`.
- `key = value` splits at the **first** `=`, so values may contain `=`. Key and value are trimmed.
- Anything else is an error that names the **line number**.

```java
String[] lines = text.split("\n", -1);
for (int i = 0; i < lines.length; i++) {
    String line = lines[i].strip();
    if (line.isEmpty() || line.startsWith("#")) continue;
    if (line.startsWith("[") && line.endsWith("]")) { section = line.substring(1, line.length() - 1).strip(); continue; }
    int eq = line.indexOf('=');
    if (eq <= 0) throw new IllegalArgumentException("line " + (i + 1) + ": expected key = value");
    // ...
}
```

### Errors people can act on
"Invalid config" makes users delete the whole file. "line 7: expected key = value" lets them fix one typo. Always carry the location into the message.

### Writing it back
A writer should produce text the parser reads back to the **same map** (a *round trip*). Sorting keys keeps the file stable, so diffs and backups stay readable.

:::quiz config-first-equals
Why split `url = https://x.y/?a=b` at the first `=`?
- [x] So the value keeps its own `=` characters
- [ ] Because keys can contain `=`
- [ ] The last `=` is always a typo
> Keys never contain `=`, values sometimes do. Splitting at the first one handles both.
:::
