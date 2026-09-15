---
title: Types, variables and literals
minutes: 8
exercises: basics-ticks, basics-safe-add
---
Java has eight **primitive types** and everything else is an object reference. The primitives are the ones you pick most often in game code:

- `int` — 32-bit whole numbers, about ±2.1 billion. The default for counts, ticks and indices.
- `long` — 64-bit whole numbers. Use it for timestamps like `System.currentTimeMillis()`.
- `double` — 64-bit floating point. The default for positions and maths.
- `float` — 32-bit floating point. Rendering code uses it because GPUs do.
- `boolean`, `char` (one UTF-16 unit), `byte`, `short`.

### Literals and `var`
Write `1_000_000` for readability, `5L` for a long, `0.5f` for a float. Inside a method, `var` lets the compiler infer the type from the right-hand side — the variable is still statically typed.

```java
int ticks = 45;
long now = System.currentTimeMillis();
var speed = 0.25;          // double
float partial = 0.5f;      // float needs the f
```

### Integer division and overflow
Dividing two `int`s throws away the fraction: `7 / 2` is `3`. Make one side a `double` first (`7 / 2.0` or `(double) a / b`) when you want `3.5`.

Whole-number types **wrap around** silently when they overflow: `Integer.MAX_VALUE + 1` is `Integer.MIN_VALUE`. Widen to `long` before adding or multiplying big values, or use `Math.addExact`, which throws instead of wrapping.

```java
int a = 2_000_000_000, b = 2_000_000_000;
int wrong = a + b;             // -294967296
long right = (long) a + b;     // 4000000000
```

:::modding
Minecraft runs 20 ticks per second. A cooldown of 30 ticks is `30 / 20.0 = 1.5` seconds — and `30 / 20` would be `1`, a classic source of timers that feel "off".
:::

:::quiz types-intdiv
What is the value of `int x = 7 / 2;`?
- [ ] 3.5
- [x] 3
- [ ] 4
> Both operands are `int`, so Java does integer division and drops the fraction (it truncates toward zero, it doesn't round).
:::

:::quiz types-overflow
What does `Integer.MAX_VALUE + 1` evaluate to?
- [ ] An `ArithmeticException`
- [ ] `Integer.MAX_VALUE`
- [x] `Integer.MIN_VALUE`
> `int` arithmetic wraps around silently. Only methods like `Math.addExact` throw on overflow.
:::
