---
title: A cooldown that only one thread can take
lesson: threads-sync
minutes: 9
---
@@prompt
Write `SharedCooldown` in `SharedCooldown.java`:

- `SharedCooldown(long cooldownMs)`.
- `boolean tryUse(long nowMs)` — returns `true` and starts a new cooldown when at least `cooldownMs` has passed since the last **successful** use (the very first call always succeeds); otherwise returns `false`.

It must be thread-safe: when many threads call `tryUse` with the same `nowMs` at once, **exactly one** gets `true`.
@@checks
first use succeeds: the first call returns true
waits for the cooldown: calls before the cooldown passes fail, and after it succeed
exactly one winner: racing threads with the same time produce one success
@@hint
Store the time of the last successful use in an `AtomicLong`, starting at `Long.MIN_VALUE / 2` so the first call succeeds.
@@hint
Loop: read `last`; if `nowMs - last < cooldownMs` return `false`; otherwise `compareAndSet(last, nowMs)` and return `true` if it worked (retry if another thread changed it first).
@@explanation
Check-then-act must be atomic. Compare-and-set lets exactly one thread move the timestamp forward; every other thread sees its CAS fail, re-reads the new timestamp, and correctly concludes the cooldown hasn't passed. A `synchronized` method is an equally correct, simpler alternative.
