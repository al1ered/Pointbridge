---
title: Checked, unchecked, throw and catch
minutes: 13
exercises: errors-parse-or-default, errors-parse-port, errors-retry
teaches: exceptions
---
Java has two kinds of exceptions:

- **Checked** (`IOException`, `ReflectiveOperationException`…) — the compiler forces callers to catch them or declare `throws`. They model expected failures outside your control: files, networks.
- **Unchecked** (`RuntimeException` and subclasses: `IllegalArgumentException`, `NullPointerException`, `IllegalStateException`…) — no declaration needed. They usually mean a bug or a broken rule.

`Error`s (`OutOfMemoryError`, `StackOverflowError`) are for the JVM; don't catch them.

### Throw early, with a useful message

```java
static int parsePercent(String text) {
    int value;
    try {
        value = Integer.parseInt(text.strip());
    } catch (NumberFormatException e) {
        throw new IllegalArgumentException("Not a number: \"" + text + "\"", e);   // keep the cause
    }
    if (value < 0 || value > 100) throw new IllegalArgumentException("Percent out of range: " + value);
    return value;
}
```

Passing the original exception as the **cause** keeps its stack trace in the log ("Caused by: …"). Throwing a new exception without it throws that information away.

### catch narrowly
Catch the specific exceptions you can handle. `catch (Exception e) {}` hides bugs — including ones you'll spend hours hunting later. If you catch, either recover, or rethrow with more context.

### finally
A `finally` block always runs, whether the `try` finished, returned or threw. It used to be the place to close resources; try-with-resources (next lesson) is better for that.

### Keeping every failure
When you retry and every attempt fails, throw the last exception and attach the earlier ones with `last.addSuppressed(earlier)`. They print under "Suppressed:" in the stack trace, so nothing is lost.

:::modding
Swallowing exceptions in mixin callbacks (`catch (Exception ignored) {}`) is how a module "silently does nothing". Log them at least once — `LOGGER.error("Velocity failed", e)` — so the stack trace tells you where.
:::

:::quiz errors-cause
Why pass `e` into `new IllegalArgumentException("Not a number", e)`?
- [ ] It's required by the compiler
- [x] The original exception and its stack trace appear as "Caused by" in logs
- [ ] It makes the exception checked
> Chained causes keep the full story of what went wrong, from your message down to the root failure.
:::
