---
title: Always close the session
lesson: errors-resources
minutes: 12
needs: collections-basics, compound-assignment, for-each, new-objects, primitive-types, program-structure, static-methods, throw-illegal-argument, try-catch-basics, try-with-resources
---
@@prompt
`Session.java` (given) is an `AutoCloseable` with `void send(String message) throws IOException` (it throws for the message `"boom"`) and `boolean isClosed()`.

Write `static int sendAll(Session session, List<String> messages)` in `Main.java`:

- Sends each message in order and returns how many were sent.
- The session must be **closed when the method ends** — after success and after failure.
- If sending throws `IOException`, throw an `UncheckedIOException` wrapping it (messages after the failing one aren't sent).
@@checks
sends and counts: every message is sent and counted
closes after success: the session is closed when all messages were sent
closes after failure: the session is closed even when a send fails
wraps the error: an IOException becomes an UncheckedIOException with the original cause
@@hint
`try (session) { ... }` works on an existing variable that's effectively final.
@@hint
Inside, `catch (IOException e) { throw new UncheckedIOException(e); }`.
@@explanation
try-with-resources guarantees `close()` on every path out of the block. Wrapping the checked `IOException` lets the method keep a simple signature while still carrying the original exception as the cause.
