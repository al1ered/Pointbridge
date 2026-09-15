---
title: Cancel at HEAD
lesson: reflect-mixins
minutes: 5
needs: if-else, primitive-types, program-structure, static-methods
---
@@prompt
`CallbackInfo.java` is given, with `cancel()` and `isCancelled()`. Finish `static void onTick(CallbackInfo ci, boolean freecamOn)` in `Main.java` — the body of a HEAD injection like `nil$onTick` in this lesson: when freecam is on, cancel so the original tick is skipped; otherwise leave it alone.
@@checks
cancels when freecam is on: the callback is cancelled
leaves it alone otherwise: the callback isn't cancelled
@@hint
The injected method only decides; the caller checks `isCancelled()` afterwards.
@@hint
Call `ci.cancel()` under a condition.
@@hint
`if (freecamOn) ci.cancel();`
@@explanation
Mixin inserts a call to your method at the head of `tick`, passing a `CallbackInfo`. Cancelling it makes the generated code return before the original body runs.
