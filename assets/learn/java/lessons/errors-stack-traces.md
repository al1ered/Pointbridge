---
title: Reading stack traces properly
minutes: 14
exercises: errors-first-frame, errors-trace-reader
teaches: stack-traces
---
A stack trace is the JVM telling you exactly what happened. Read it in this order:

1. **The first line**: exception type and message. `NullPointerException: Cannot invoke "Entity.getHealth()" because "target" is null` already names the variable.
2. **The "at" lines**, top down: the top frame is where it was thrown. Skip frames in `java.`, `jdk.`, `net.minecraft.` and library packages until you reach **your own package** — that's usually the line to fix, or the one that passed in the bad value.
3. **Caused by**: the real origin when exceptions were wrapped. The **last** "Caused by" is the root cause. Read it first when there's a chain.
4. **"... 12 more"**: those frames are identical to the enclosing trace; nothing is hidden that you haven't already seen.
5. **Suppressed**: extra failures attached, often from `close()`.

```text
java.lang.RuntimeException: Failed to load module config
	at nilware.nil.config.ConfigManager.load(ConfigManager.java:88)
	at nilware.nil.NilClient.onInitializeClient(NilClient.java:31)
Caused by: java.lang.NumberFormatException: For input string: "fast"
	at java.base/java.lang.Integer.parseInt(Integer.java:661)
	at nilware.nil.config.NumberSetting.read(NumberSetting.java:42)
	... 2 more
```

The root cause is `NumberFormatException` for `"fast"`, and the first frame of your own code under it is `NumberSetting.read` line 42.

### Mixin traces
With mixins, frames show the *target* class (for example `ClientPlayerEntity.tick`) plus a merged method like `handler$zbc000$onTick`. The `$` handler name tells you which of your mixins injected code there.

:::tip
When asking an agent (or anyone) for help, paste the whole trace including every "Caused by". The line you think matters is often not the one that does.
:::

:::quiz trace-root
In a trace with two "Caused by:" sections, which exception is the root cause?
- [ ] The first line of the trace
- [ ] The first "Caused by"
- [x] The last "Caused by"
> Each wrapper adds a layer on top; the last "Caused by" is the original failure everything else wraps.
:::
