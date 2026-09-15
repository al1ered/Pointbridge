---
title: A future with a fallback
lesson: threads-executors
minutes: 12
needs: executors, lambda-basics, primitive-types, program-structure, static-methods
---
@@prompt
Write `static CompletableFuture<String> withFallback(CompletableFuture<String> source, long timeoutMs, String fallback)` in `Main.java`. The returned future completes with:

- the source's value if it arrives within `timeoutMs`,
- `fallback` if the source takes longer,
- `fallback` if the source fails with any exception.

You'll need `completeOnTimeout`, `exceptionally` and `TimeUnit.MILLISECONDS` (see *CompletableFuture* and *Shutting down*).
@@checks
fast value: a quick result passes through
timeout: a slow result is replaced by the fallback
failure: a failed future gives the fallback
@@hint
`source.completeOnTimeout(fallback, timeoutMs, TimeUnit.MILLISECONDS)` handles the slow case.
@@hint
`.exceptionally(error -> fallback)` handles failures. Chain both.
@@explanation
`completeOnTimeout` races the source against a timer, and `exceptionally` maps any failure to a value. The result always completes, so callers can wait on it without try/catch.
