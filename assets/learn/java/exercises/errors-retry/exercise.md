---
title: Retry with suppressed exceptions
lesson: errors-basics
minutes: 15
needs: collections-basics, compound-assignment, for-each, for-loop, functional-interfaces, generic-methods, if-else, new-objects, primitive-types, program-structure, static-methods, string-concat, throw-illegal-argument, try-catch-basics
---
@@prompt
Write `static <T> T retry(int attempts, Supplier<T> action)` in `Main.java`:

- Calls `action.get()` up to `attempts` times and returns the first result that doesn't throw.
- If every attempt throws a `RuntimeException`, rethrow the **last** one, with the earlier ones attached via `addSuppressed` (in order).
- `attempts` below `1` throws `IllegalArgumentException` without calling `action`.

You'll need `addSuppressed` (see *Keeping every failure*).
@@checks
first success: returns as soon as an attempt succeeds
retries failures: failing attempts are retried up to the limit
last error with suppressed: after all attempts fail the last exception is thrown with earlier ones suppressed
bad attempts: attempts below 1 throw without running the action
@@hint
Keep a `List<RuntimeException>` of failures as you loop.
@@hint
After the loop, take the last failure, call `last.addSuppressed(earlier)` for each earlier one, and `throw last`.
@@explanation
Suppressed exceptions keep every failure visible in one stack trace ("Suppressed: …") without inventing a new exception type. Rethrowing the last failure matches what a caller would see if they'd tried once more.
