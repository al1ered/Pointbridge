---
title: Strings and StringBuilder
minutes: 14
exercises: basics-coords, basics-progress-bar
teaches: new-objects, string-equals, string-format, string-methods, stringbuilder
---
A `String` is **immutable**: methods like `toUpperCase()` or `replace()` return a new string and leave the original alone. That makes strings safe to share, and it's why building text in a loop with `+=` creates a pile of garbage.

### equals, not ==
`==` asks "is this the same object?", `equals` asks "same characters?". String literals are often the same object, so `==` sometimes *seems* to work — and then fails for text you read from a file or built at runtime.

```java
String a = "hard";
String b = new StringBuilder("ha").append("rd").toString();
boolean same = a == b;         // false
boolean equal = a.equals(b);   // true
```

### Everyday methods
`length()`, `charAt(i)`, `substring(start, end)` (end exclusive), `indexOf`, `contains`, `startsWith`, `split(",")`, `strip()` (trims whitespace), `isBlank()`, `toLowerCase()`, `isEmpty()`, `trim()`, `endsWith`, `lastIndexOf`, `replace`, `repeat(n)`, `toLowerCase()`, `String.join(", ", parts)` and `"%d/%d".formatted(hp, max)`.

In a format string, `%d` stands for a whole number, `%s` for any value, `%.1f` for a decimal with one digit after the point and `%02X` for a two-digit hex number. `"X: %.1f".formatted(12.345)` gives `X: 12.3`, and `String.format("%d/%d", 5, 20)` does the same as `.formatted`.

### StringBuilder
When you build text piece by piece, use one `StringBuilder` and call `toString()` at the end.

```java
StringBuilder sb = new StringBuilder();
for (int i = 0; i < 10; i++) sb.append(i < filled ? '#' : '-');
String bar = sb.toString();
```

### Text blocks
Triple quotes keep line breaks and strip the common indentation — handy for JSON or help text:

```java
String help = """
    .toggle <module>
    .bind <module> <key>
    """;
```

:::modding
HUD code runs every frame. `String.format` there allocates every frame too; cache the text and rebuild it only when the value changes.
:::

:::quiz strings-eq
Which comparison reliably checks whether `name` holds the text `"Steve"`?
- [ ] `name == "Steve"`
- [x] `"Steve".equals(name)`
- [ ] `name.hashCode() == 0`
> `equals` compares characters. Writing the literal first also avoids a `NullPointerException` when `name` is `null`.
:::
