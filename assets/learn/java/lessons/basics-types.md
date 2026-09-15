---
title: Types, numbers and conversions
minutes: 15
exercises: basics-hearts, basics-ticks, basics-safe-add
teaches: arithmetic, chars, compound-assignment, double-division, integer-division, math-floor-ceil, math-helpers, math-round, narrowing-cast, number-literals, number-to-text, overflow, parse-numbers, primitive-types, println, program-structure, static-methods, string-concat, var, widening
---
Java has eight **primitive types** and everything else is an object reference. The primitives are the ones you pick most often in game code:

- `int` — 32-bit whole numbers, about ±2.1 billion. The default for counts, ticks and indices.
- `long` — 64-bit whole numbers. Use it for timestamps like `System.currentTimeMillis()`.
- `double` — 64-bit floating point. The default for positions and maths.
- `float` — 32-bit floating point. Rendering code uses it because GPUs do.
- `boolean` (`true` or `false`), `char` (one character), `byte`, `short`.

### How an exercise file looks
Every exercise gives you a class with **static methods** to finish. A method lists its parameters in brackets and says what type it gives back; `return` hands that value back to the caller. `main` is where a program starts, and `System.out.println` prints a line.

```java
public class Main {
    static int doubled(int value) {     // takes an int, gives back an int
        return value * 2;
    }

    public static void main(String[] args) {
        int hp = doubled(10);
        System.out.println("Health: " + hp);    // prints Health: 20
    }
}
```

`+` between text and a number glues them together: `"Health: " + 20` is the text `Health: 20`.

### Literals and `var`
Write `1_000_000` for readability, `5L` for a long, `0.5f` for a float. A `char` goes in single quotes, `'d'`, while text goes in double quotes, `"diamond"`. Inside a method, `var` lets the compiler infer the type from the right-hand side — the variable is still statically typed.

```java
int ticks = 45;
long now = System.currentTimeMillis();
var speed = 0.25;          // double
float partial = 0.5f;      // float needs the f
char block = 'd';
```

### Arithmetic
`+ - * /` work as you'd expect, and `%` gives the **remainder** of a division: `7 % 3` is `1`, and `ticks % 20 == 0` is true on every whole second. `hp += 5` is short for `hp = hp + 5`; `count++` adds one and `count--` takes one away.

### Integer division and overflow
Integer division drops the fraction: when both sides of `/` are whole numbers, the result is whole too. `7 / 2` is `3`, and `5 / 20` is `0`.

Whole-number types **wrap around** silently when they overflow: `Integer.MAX_VALUE + 1` is `Integer.MIN_VALUE`. Every number type has these limits: `Long.MIN_VALUE`, `Long.MAX_VALUE`, and `Double.MAX_VALUE` (the largest double). Widen to `long` before adding or multiplying big values, or use `Math.addExact`, which throws instead of wrapping.

```java
int a = 2_000_000_000, b = 2_000_000_000;
int wrong = a + b;             // -294967296
long right = (long) a + b;     // 4000000000
```

### Converting between numbers
**Widening** — going to a bigger type — happens automatically: an `int` fits in a `long`, and a `long` fits in a `double`. Going the other way can lose information, so you write a **cast**, the target type in brackets:

```java
double exact = 3.99;
int cut = (int) 3.99;          // 3: a cast chops the fraction off, it never rounds
int negative = (int) -3.99;    // -3: it cuts toward zero
long big = 5_000_000_000L;
int wrapped = (int) big;       // garbage: the number doesn't fit
```

To keep the fraction in a division, make one side a `double` first. A literal with a decimal point is a `double`, or cast a variable:

```java
int ticks = 30;
double seconds = ticks / 20.0;          // 1.5
double ratio = (double) ticks / 20;     // 1.5 too: cast first, then divide
double wrong = ticks / 20;              // 1.0: the int division already happened
```

To round instead of chop, use the `Math` class. `Math.round` gives the **nearest** whole number, but as a `long` for a `double` input (an `int` for a `float`), so cast it when you need an `int`. `Math.floor` rounds down and `Math.ceil` rounds up; both give back a `double`.

```java
int nearest = (int) Math.round(29.6);   // 30
int down = (int) Math.floor(29.6);      // 29
int up = (int) Math.ceil(29.2);         // 30
int blockX = (int) Math.floor(-0.5);    // -1: floor, not a cast, for negative coordinates
```

Text and numbers convert with methods, never with a cast:

```java
int port = Integer.parseInt("25565");        // text to int
double scale = Double.parseDouble("1.5");    // text to double
boolean on = Boolean.parseBoolean("true");   // text to boolean
String label = String.valueOf(42);           // number to text
String shown = "" + 42;                      // also "42"
```

### The Math class
`Math.min(a, b)` and `Math.max(a, b)` pick the smaller or larger value, `Math.abs(x)` drops the sign, `Math.sqrt(x)` is the square root, `Math.pow(x, 2)` raises to a power, and `Math.PI` is π. Clamping a value into a range is `Math.max(min, Math.min(max, value))`.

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

:::quiz types-cast
You have `double seconds = 1.6;`. Which line gives the nearest whole number of seconds as an `int`?
- [ ] `int s = (int) seconds;`
- [x] `int s = (int) Math.round(seconds);`
- [ ] `int s = Math.round(seconds);`
> A cast chops 1.6 down to 1. `Math.round` gives 2, but as a `long`, so it needs the `(int)` cast; without it the line doesn't compile.
:::

:::quiz types-overflow
What does `Integer.MAX_VALUE + 1` evaluate to?
- [ ] An `ArithmeticException`
- [ ] `Integer.MAX_VALUE`
- [x] `Integer.MIN_VALUE`
> `int` arithmetic wraps around silently. Only methods like `Math.addExact` throw on overflow.
:::
