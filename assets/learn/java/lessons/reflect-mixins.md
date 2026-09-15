---
title: How mixins work: injection points and callbacks
minutes: 15
exercises: reflect-cancel-tick, reflect-inject
teaches: mixins-concept
---
Minecraft ships as compiled classes you can't edit. **Mixin** changes them while they load: it reads your mixin class, and **rewrites the bytecode** of the target class to call your code at chosen points.

```java
@Mixin(ClientPlayerEntity.class)
public abstract class ClientPlayerEntityMixin {
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void nil$onTick(CallbackInfo ci) {
        if (Freecam.INSTANCE.isEnabled()) ci.cancel();     // skip the original tick
    }
}
```

### What that becomes
Conceptually, the target method is rewritten like this:

```java
public void tick() {
    CallbackInfo ci = new CallbackInfo("tick", true);
    nil$onTick(ci);                    // your HEAD injection, merged into the class
    if (ci.isCancelled()) return;
    // ... the original body ...
}
```

- **HEAD** runs before the original body; with `cancellable = true`, `ci.cancel()` returns early.
- **RETURN** runs before every `return`; a `CallbackInfoReturnable<T>` can read and **replace** the return value with `setReturnValue`.
- **INVOKE** targets a specific method call inside the body (`@At(value = "INVOKE", target = "...")`) — the most precise and the most fragile.
- `@Redirect`, `@ModifyVariable`, `@ModifyArg` and `@Overwrite` change other things; prefer `@Inject` because several mods can inject into the same method, while overwrites and redirects conflict.

### Why mixins break
Injection points refer to method names, descriptors and call targets in the target class. When Minecraft updates and a method is renamed or restructured, the injection can't find its point: you get `InvalidInjectionException` at startup, or worse, it silently injects into the wrong call.

:::modding
Name your handlers with a prefix (`nil$onTick`) so crash reports show which mod injected the code, and keep the logic in a normal class the mixin calls — the mixin stays small and easy to port.
:::

:::quiz mixin-cancel
In a `@Inject(at = @At("HEAD"), cancellable = true)` handler, what does `ci.cancel()` do?
- [x] Returns from the target method before its original body runs
- [ ] Removes the mixin from the class
- [ ] Throws an exception in the target method
> The injected code checks `isCancelled()` right after your callback and returns early.
:::
