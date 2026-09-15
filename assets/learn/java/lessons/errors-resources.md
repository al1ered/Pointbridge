---
title: try-with-resources and custom exceptions
minutes: 13
exercises: errors-require-name, errors-session, errors-config
teaches: try-with-resources
---
Anything that holds an OS resource (files, sockets, streams) must be **closed**, even when something throws halfway. `try`-with-resources does it for you:

```java
try (BufferedReader in = Files.newBufferedReader(path)) {
    return in.readLine();
}   // in.close() runs here, always
```

Any class implementing `AutoCloseable` works. Several resources close in **reverse** order of opening. If both the body and `close()` throw, you get the body's exception with the `close()` one attached as **suppressed** — nothing is lost.

### Custom exceptions
Create your own type when callers need to react to a specific failure or when you need extra data:

```java
public class ConfigException extends Exception {        // checked: callers must handle it
    private final String key;

    public ConfigException(String key, String reason, Throwable cause) {
        super("Bad value for " + key + ": " + reason, cause);
        this.key = key;
    }

    public String key() { return key; }
}
```

Extend `Exception` for a checked exception the caller is expected to handle (bad config), or `RuntimeException` for programming errors.

### Wrapping checked exceptions
When a checked exception can't be handled at this level but the method can't declare it (for example inside a lambda), wrap it: `throw new UncheckedIOException(e)` for `IOException`, or a `RuntimeException` with the cause.

:::quiz twr-order
`try (A a = new A(); B b = new B()) { ... }` — in which order are they closed?
- [ ] a, then b
- [x] b, then a
- [ ] Whichever finishes first
> Resources close in reverse order of opening, so later resources (which may depend on earlier ones) close first.
:::
