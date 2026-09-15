---
title: Simulate injection points
lesson: reflect-mixins
minutes: 20
needs: access-modifiers, class-tokens, classes-objects, collections-basics, final-fields, for-each, functional-interfaces, if-else, lambda-basics, maps, new-objects, special-collections
---
@@prompt
Build a tiny plain-Java version of what Mixin generates. Given: `At.java` (`HEAD`, `RETURN`), `CallbackInfo.java` (`cancel()`, `isCancelled()`, `setReturnValue(Object)`, `getReturnValue()`) and `Callback.java` (`void run(CallbackInfo info)`).

Write `Injector` in `Injector.java`:

- `void inject(String method, At at, Callback callback)` — registers a callback for a method name.
- `Object invoke(String method, Supplier<Object> original)` — simulates calling the method:
  1. Create one `CallbackInfo`. Run the method's `HEAD` callbacks in registration order. As soon as one cancels, stop: skip the remaining HEAD callbacks and the original, and return `info.getReturnValue()`.
  2. Otherwise run `original`, store its result with `info.setReturnValue(result)`, run the `RETURN` callbacks in order (they may replace the return value), and return `info.getReturnValue()`.

Callbacks for other method names never run.

You'll need `List.of` (see *Unmodifiable lists* in *Lists and changing them safely*).
@@checks
no injections: invoking with no callbacks returns the original result
head runs first: HEAD callbacks run in order before the original
cancel skips the rest: cancelling skips later HEAD callbacks and the original
return can replace the value: RETURN callbacks see and can replace the result
methods are separate: callbacks only run for their own method
@@hint
Store callbacks in a `Map<String, List<Callback>>` per injection point, or a list of small records `(method, at, callback)`.
@@hint
Loop HEAD callbacks, checking `info.isCancelled()` after each one.
@@explanation
This is the essence of `@Inject`: the target method gets a callback object, HEAD handlers can end the method early, and RETURN handlers see and adjust the result. Mixin does the same by rewriting bytecode instead of wrapping a `Supplier`.
